package com.orderpilot.agent.ai;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Primary model behind a circuit breaker, with a fallback model from another provider.
 *
 *   closed     every call goes to the primary; failures and timeouts are counted
 *   open       too many failures: calls go straight to the fallback (no waiting on a dead provider)
 *   half-open  after 30 s a few calls try the primary again; success closes the breaker
 *
 * Wrapping the ChatModel (not the ChatClient) means advisors such as chat memory run only once,
 * whichever model answers. Each pod has its own breaker, which is normal for client-side breakers.
 */
public class ResilientChatModel implements ChatModel {

    private static final Logger log = LoggerFactory.getLogger(ResilientChatModel.class);

    /**
     * Provider-neutral defaults that ChatClient merges into every prompt. The model name is
     * set per provider just before each call (forModel).
     */
    private static final ChatOptions NEUTRAL_OPTIONS = OpenAiChatOptions.builder().build();

    private final String name;
    private final ChatModel primary;
    private final ChatModel fallback;
    private final CircuitBreaker breaker;
    private final Duration callTimeout;
    private final Duration firstTokenTimeout;
    private final MeterRegistry registry;

    public ResilientChatModel(String name, ChatModel primary, ChatModel fallback, CircuitBreaker breaker,
                              Duration callTimeout, Duration firstTokenTimeout, MeterRegistry registry) {
        this.registry = registry;
        // orderpilot_llm_circuit_open{model="large|small"}: 1 while the breaker is open (Grafana)
        Gauge.builder("orderpilot.llm.circuit.open", breaker,
                        b -> b.getState() == CircuitBreaker.State.OPEN ? 1 : 0)
                .tag("model", name)
                .register(registry);
        this.name = name;
        this.primary = primary;
        this.fallback = fallback;
        this.breaker = breaker;
        this.callTimeout = callTimeout;
        this.firstTokenTimeout = firstTokenTimeout;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        if (fallback == null) {
            return primary.call(forModel(prompt, primary));
        }
        if (!breaker.tryAcquirePermission()) {
            log.debug("{}: circuit open, using the fallback model", name);
            countFallback("circuit_open");
            return fallback.call(forModel(prompt, fallback));
        }
        long start = System.nanoTime();
        try {
            ChatResponse response = Mono.fromCallable(() -> primary.call(forModel(prompt, primary)))
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(callTimeout)
                    .block();
            breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            return response;
        } catch (RuntimeException e) {
            breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
            log.warn("{}: primary model failed ({}), using the fallback model", name, e.toString());
            countFallback("error");
            return fallback.call(forModel(prompt, fallback));
        }
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        if (fallback == null) {
            return primary.stream(forModel(prompt, primary));
        }
        return Flux.defer(() -> {
            if (!breaker.tryAcquirePermission()) {
                log.debug("{}: circuit open, streaming from the fallback model", name);
                countFallback("circuit_open");
                return fallback.stream(forModel(prompt, fallback));
            }
            long start = System.nanoTime();
            AtomicBoolean started = new AtomicBoolean();
            return primary.stream(forModel(prompt, primary))
                    // Only the FIRST token has a deadline; a long answer may take longer in total
                    .timeout(Mono.delay(firstTokenTimeout), item -> Mono.never())
                    .doOnNext(r -> started.set(true))
                    .doOnComplete(() -> breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS))
                    .doOnCancel(breaker::releasePermission)
                    .onErrorResume(e -> {
                        breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
                        if (started.get()) {
                            return Flux.error(e);   // half an answer is already on screen: don't mix two models
                        }
                        log.warn("{}: primary model failed before answering ({}), using the fallback model",
                                name, e.toString());
                        countFallback("error");
                        return fallback.stream(forModel(prompt, fallback));
                    });
        });
    }

    /**
     * Spring AI 2.0: ChatClient builds every prompt's options from getOptions().
     * Not overriding it gives generic DefaultChatOptions, which OpenAiChatModel cannot use
     * (ClassCastException). Returning OpenAiChatOptions without a model name keeps the
     * options OpenAI-typed and lets each provider use its own model.
     */
    @Override
    public ChatOptions getOptions() {
        return NEUTRAL_OPTIONS;
    }

    /** Older name of getOptions(), deprecated in 2.0; kept consistent. */
    @Override
    @SuppressWarnings("deprecation")
    public ChatOptions getDefaultOptions() {
        return NEUTRAL_OPTIONS;
    }

    /**
     * The prompt's options carry a model name (OpenAiChatOptions fills in a default, gpt-5-mini).
     * Set it to the model of the provider that will actually answer: gpt-oss on Groq, Gemini on the fallback.
     */
    private static Prompt forModel(Prompt prompt, ChatModel target) {
        ChatOptions options = prompt.getOptions();
        String model = target.getOptions() == null ? null : target.getOptions().getModel();
        if (options == null || model == null) {
            return prompt;
        }
        ChatOptions.Builder<?> builder = options.mutate();
        builder.model(model);
        return new Prompt(prompt.getInstructions(), builder.build());
    }

    /** orderpilot_llm_fallback_total{model, reason="error|circuit_open"} */
    private void countFallback(String reason) {
        registry.counter("orderpilot.llm.fallback", "model", name, "reason", reason).increment();
    }

    public CircuitBreaker.State state() {
        return breaker.getState();
    }
}
