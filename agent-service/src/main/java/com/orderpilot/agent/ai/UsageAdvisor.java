package com.orderpilot.agent.ai;

import java.util.concurrent.atomic.AtomicLong;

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
 * Counts the tokens each user spends, for the daily budget (UsageLimits).
 * The user comes from the advisor parameter USER; calls without it are not counted.
 * Uses the provider's reported usage; when a stream reports none, estimates ~4 characters per token.
 */
@Component
public class UsageAdvisor implements CallAdvisor, StreamAdvisor {

    public static final String USER = "orderpilot.user";

    private final UsageLimits limits;

    public UsageAdvisor(UsageLimits limits) {
        this.limits = limits;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        String user = user(request);
        if (user != null) {
            long tokens = reported(response.chatResponse());
            limits.addTokens(user, tokens > 0 ? tokens : estimate(request, text(response.chatResponse())));
        }
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String user = user(request);
        if (user == null) {
            return chain.nextStream(request);
        }
        AtomicLong reported = new AtomicLong();
        StringBuilder answer = new StringBuilder();
        return chain.nextStream(request)
                .doOnNext(r -> {
                    reported.addAndGet(reported(r.chatResponse()));
                    answer.append(text(r.chatResponse()));
                })
                .doFinally(signal -> limits.addTokens(user,
                        reported.get() > 0 ? reported.get() : estimate(request, answer.toString())));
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

    private static long reported(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return 0;
        }
        Usage usage = response.getMetadata().getUsage();
        return usage == null || usage.getTotalTokens() == null ? 0 : usage.getTotalTokens();
    }

    private static String text(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static long estimate(ChatClientRequest request, String answer) {
        String prompt = request.prompt() == null ? "" : request.prompt().getContents();
        return (prompt.length() + answer.length()) / 4;
    }
}
