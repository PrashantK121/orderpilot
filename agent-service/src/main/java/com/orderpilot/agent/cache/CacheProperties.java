package com.orderpilot.agent.cache;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.cache.* */
@ConfigurationProperties("app.cache")
public record CacheProperties(boolean enabled, double similarityThreshold, Duration ttl) {
}
