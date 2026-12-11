package com.orderpilot.mcp.rules;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.TreeMap;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;

/**
 * Read-only actuator endpoint: GET /actuator/apprules shows what THIS pod currently has cached.
 * Key = rule group (e.g. "returns"), value = the rules loaded for it.
 * Safe to expose internally because rules are not secret; never route it through the public gateway.
 */
@Component
@Endpoint(id = "apprules")
public class AppRulesCacheEndpoint {

    private final CacheManager cacheManager;

    public AppRulesCacheEndpoint(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @ReadOperation
    public CacheSnapshot cached() {
        Cache cache = cacheManager.getCache(AppRuleRepository.CACHE);
        if (cache == null) {
            return new CacheSnapshot(null, Map.of());
        }
        @SuppressWarnings("unchecked")
        var caffeine = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        var expiration = caffeine.policy().expireAfterWrite();
        String configuredTtl = expiration
                .map(policy -> Duration.ofNanos(policy.getExpiresAfter(TimeUnit.NANOSECONDS)).toString())
                .orElse(null);
        Map<Object, CachedEntry> entries = new TreeMap<>();
        caffeine.asMap().forEach((key, value) -> {
            String expiresIn = expiration.flatMap(policy -> {
                var age = policy.ageOf(key, TimeUnit.NANOSECONDS);
                if (age.isEmpty()) {
                    return Optional.empty();
                }
                long remainingNanos = Math.max(
                        0, policy.getExpiresAfter(TimeUnit.NANOSECONDS) - age.getAsLong());
                return Optional.of(Duration.ofNanos(remainingNanos).toString());
            }).orElse(null);
            entries.put(key, new CachedEntry(value, expiresIn));
        });
        return new CacheSnapshot(configuredTtl, entries);
    }

    public record CacheSnapshot(String configuredTtl, Map<Object, CachedEntry> entries) {}

    public record CachedEntry(Object value, String expiresIn) {}
}
