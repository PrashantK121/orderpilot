package com.orderpilot.agent.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.limits.* : per-user protection against abuse and runaway cost. */
@ConfigurationProperties("app.limits")
public record LimitProperties(int messagesPerMinute, long dailyTokens) {
}
