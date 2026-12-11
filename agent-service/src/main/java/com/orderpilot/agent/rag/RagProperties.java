package com.orderpilot.agent.rag;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param topK                how many chunks to retrieve per question
 * @param similarityThreshold 0..1; chunks below this similarity are ignored
 */
@ConfigurationProperties("app.rag")
public record RagProperties(int topK, double similarityThreshold) {
}
