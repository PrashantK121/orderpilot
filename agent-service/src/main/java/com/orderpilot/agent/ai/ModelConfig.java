package com.orderpilot.agent.ai;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.util.StringUtils;

/**
 * Model routing and fallback.
 *
 *   chatModel (primary bean)  large model (gpt-oss-120b on Groq)  -> fallback: Gemini
 *   smallChatModel            small model (gpt-oss-20b on Groq)  -> fallback: Gemini
 *                             for routing and reviewing replies: cheaper and faster
 *
 * All models use the OpenAI-compatible API, so switching providers is configuration only.
 */
@Configuration
public class ModelConfig {

    private static final Logger log = LoggerFactory.getLogger(ModelConfig.class);

    /** The ChatModel every ChatClient.Builder uses: large model + fallback. */
    @Bean
    @Primary
    ResilientChatModel resilientChatModel(OpenAiChatModel openAiChatModel, AiProperties ai,
                                          ObjectProvider<ObservationRegistry> observations, MeterRegistry meters) {
        return new ResilientChatModel("large", openAiChatModel, fallbackModel(ai, observations),
                breaker("llm-large"), ai.callTimeout(), ai.firstTokenTimeout(), meters);
    }

    /** Small model + fallback, for cheap classification and checking work. */
    @Bean
    ResilientChatModel smallChatModel(AiProperties ai, ObjectProvider<ObservationRegistry> observations,
                                      @Value("${spring.ai.openai.base-url}") String groqUrl,
                                      @Value("${spring.ai.openai.api-key}") String groqKey,
                                      MeterRegistry meters) {
        ChatModel small = openAiCompatible(groqUrl, groqKey, ai.smallModel(), observations);
        return new ResilientChatModel("small", small, fallbackModel(ai, observations),
                breaker("llm-small"), ai.callTimeout(), ai.firstTokenTimeout(), meters);
    }

    @Bean
    ChatClient smallChatClient(@Qualifier("smallChatModel") ChatModel smallChatModel, UsageAdvisor usage) {
        return ChatClient.builder(smallChatModel).defaultAdvisors(usage).build();
    }

    private static ChatModel fallbackModel(AiProperties ai, ObjectProvider<ObservationRegistry> observations) {
        AiProperties.Fallback f = ai.fallback();
        if (f == null || !f.enabled() || !StringUtils.hasText(f.apiKey())) {
            log.warn("No fallback model configured: LLM calls have no second provider");
            return null;
        }
        log.info("Fallback model: {} at {}", f.model(), f.baseUrl());
        return openAiCompatible(f.baseUrl(), f.apiKey(), f.model(), observations);
    }

    private static ChatModel openAiCompatible(String baseUrl, String apiKey, String model,
                                              ObjectProvider<ObservationRegistry> observations) {
        return OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                        .baseUrl(baseUrl)
                        .apiKey(apiKey)
                        .model(model)
                        .build())
                .observationRegistry(observations.getIfAvailable(() -> ObservationRegistry.NOOP))
                .build();
    }

    /** Opens after 50% of the last 10 calls failed (min. 4); tries again after 30 s. */
    private static CircuitBreaker breaker(String name) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(10)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();
        CircuitBreaker breaker = CircuitBreaker.of(name, config);
        breaker.getEventPublisher().onStateTransition(e ->
                log.warn("Circuit breaker {}: {}", name, e.getStateTransition()));
        return breaker;
    }
}
