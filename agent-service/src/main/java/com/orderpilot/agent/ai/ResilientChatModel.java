package com.orderpilot.agent.ai;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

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
     * No model name here: ChatClient merges these defaults into every prompt. Left empty,
     * each provider uses its own model (gpt-oss on Groq, Gemini on the fallback).
     */
    private static final ChatOptions NEUTRAL_OPTIONS = OpenAiChatOptions.builder().build();

    private final String name;
    private final ChatModel primary;
    private final ChatModel fallback;
    private final CircuitBreaker breaker;
    private final Duration callTimeout;
    private final Duration firstTokenTimeout;

    public ResilientChatModel(String name, ChatModel primary, ChatModel fallback, CircuitBreaker breaker,
                              Duration callTimeout, Duration firstTokenTimeout) {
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
                        return fallback.stream(forModel(prompt, fallback));
                    });
        });
    }

    /** Spring AI 2.0 builds each prompt's options from getOptions(). Must be OpenAI-typed, with no model name. */
    @Override
    public ChatOptions getOptions() {
        return NEUTRAL_OPTIONS;
    }

    @Override
    @SuppressWarnings("deprecation")
    public ChatOptions getDefaultOptions() {
        return NEUTRAL_OPTIONS;
    }
    public CircuitBreaker.State state() {
        return breaker.getState();
    }

    /** Set the prompt's model to the provider that will answer: gpt-oss on Groq, Gemini on the fallback. */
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
}
