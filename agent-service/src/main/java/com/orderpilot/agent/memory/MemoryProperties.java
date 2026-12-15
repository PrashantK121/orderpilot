package com.orderpilot.agent.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.memory.* */
@ConfigurationProperties("app.memory")
public record MemoryProperties(int maxMessages, int keepRecent) {
}
