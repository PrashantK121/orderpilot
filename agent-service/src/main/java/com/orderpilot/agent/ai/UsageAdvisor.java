package com.orderpilot.agent.ai;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;

/**
 * Counts the tokens each user spends:
 *   - daily budget (UsageLimits, Redis)
 *   - metrics per user and model, with cost (UsageMetrics, Prometheus/Grafana)
 * The user comes from the advisor parameter USER; calls without it are not counted.
 * Uses the provider's reported usage; when a stream reports none, estimates ~4 characters per token.
 */
@Component
public class UsageAdvisor implements CallAdvisor, StreamAdvisor {

    public static final String USER = "orderpilot.user";

    private final UsageLimits limits;
    private final UsageMetrics metrics;

    public UsageAdvisor(UsageLimits limits, UsageMetrics metrics) {
        this.limits = limits;
        this.metrics = metrics;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        String user = user(request);
        if (user != null) {
            ChatResponse r = response.chatResponse();
            long in = promptTokens(r);
            long out = completionTokens(r);
            if (in + out == 0) {
                in = estimate(prompt(request));
                out = estimate(text(r));
            }
            record(user, model(r), in, out);
        }
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String user = user(request);
        if (user == null) {
            return chain.nextStream(request);
        }
        AtomicLong in = new AtomicLong();
        AtomicLong out = new AtomicLong();
        AtomicReference<String> model = new AtomicReference<>();
        StringBuilder answer = new StringBuilder();
        return chain.nextStream(request)
                .doOnNext(resp -> {
                    ChatResponse r = resp.chatResponse();
                    in.addAndGet(promptTokens(r));
                    out.addAndGet(completionTokens(r));
                    answer.append(text(r));
                    String m = model(r);
                    if (m != null && !m.isBlank()) {
                        model.set(m);
                    }
                })
                .doFinally(signal -> {
                    long i = in.get();
                    long o = out.get();
                    if (i + o == 0) {
                        i = estimate(prompt(request));
                        o = estimate(answer.toString());
                    }
                    record(user, model.get(), i, o);
                });
    }

    private void record(String user, String model, long in, long out) {
        limits.addTokens(user, in + out);
        metrics.record(user, model, in, out);
    }

    @Override
    public String getName() {
        return "UsageAdvisor";
    }

    /** Outermost advisor: sees the final response, after memory and RAG. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    private static String user(ChatClientRequest request) {
        Object user = request.context().get(USER);
        return user == null ? null : user.toString();
    }

    private static Usage usage(ChatResponse r) {
        return r == null || r.getMetadata() == null ? null : r.getMetadata().getUsage();
    }

    private static long promptTokens(ChatResponse r) {
        Usage u = usage(r);
        return u == null || u.getPromptTokens() == null ? 0 : u.getPromptTokens();
    }

    private static long completionTokens(ChatResponse r) {
        Usage u = usage(r);
        return u == null || u.getCompletionTokens() == null ? 0 : u.getCompletionTokens();
    }

    private static String model(ChatResponse r) {
        return r == null || r.getMetadata() == null ? null : r.getMetadata().getModel();
    }

    private static String text(ChatResponse r) {
        if (r == null || r.getResult() == null || r.getResult().getOutput() == null) {
            return "";
        }
        String text = r.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static String prompt(ChatClientRequest request) {
        return request.prompt() == null ? "" : request.prompt().getContents();
    }

    private static long estimate(String text) {
        return text == null ? 0 : text.length() / 4;
    }
}
