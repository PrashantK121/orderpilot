package com.orderpilot.mcp.rules;

import java.util.Map;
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
    public Map<Object, Object> cached() {
        Cache cache = cacheManager.getCache(AppRuleRepository.CACHE);
        if (cache == null) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        var caffeine = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        return new TreeMap<>(caffeine.asMap());
    }
}
