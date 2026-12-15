package com.orderpilot.agent.ai;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.ai.* */
@ConfigurationProperties("app.ai")
public record AiProperties(
        String smallModel,
        Fallback fallback,
        Duration callTimeout,
        Duration firstTokenTimeout) {

    public record Fallback(boolean enabled, String baseUrl, String apiKey, String model) {
    }
}
