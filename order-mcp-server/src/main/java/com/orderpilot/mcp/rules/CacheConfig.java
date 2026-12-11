package com.orderpilot.mcp.rules;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/** Turns on Spring's cache abstraction; Caffeine is picked up automatically from the classpath. */
@Configuration
@EnableCaching
public class CacheConfig {
}
