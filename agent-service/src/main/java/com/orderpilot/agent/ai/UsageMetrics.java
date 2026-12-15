package com.orderpilot.agent.ai;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Component;

/**
 * Token and cost metrics per user and model, scraped by Prometheus:
 *   orderpilot_llm_tokens_total{user, model, operation="chat|embedding", type="input|output"}
 *   orderpilot_llm_cost_usd_total{user, model, operation}
 *
 * A "user" label is fine for a demo with a few users. With thousands of users, label by
 * tenant or plan instead and keep per-user numbers in a database (labels must stay low-cardinality).
 */
@Component
public class UsageMetrics {

    private final MeterRegistry registry;
    private final PricingProperties pricing;

    public UsageMetrics(MeterRegistry registry, PricingProperties pricing) {
        this.registry = registry;
        this.pricing = pricing;
    }

    /** A chat model call (answers, routing, reviews, summaries). */
    public void record(String user, String model, long inputTokens, long outputTokens) {
        record(user, model, "chat", inputTokens, outputTokens);
    }

    /** Embedding a document's chunks when it is uploaded (input tokens only). */
    public void recordEmbedding(String user, String model, long tokens) {
        record(user, model, "embedding", tokens, 0);
    }

    private void record(String user, String model, String operation, long inputTokens, long outputTokens) {
        String m = model == null || model.isBlank() ? "unknown" : model;
        // Every meter with the same name must have the same tag keys (Prometheus rule)
        Counter.builder("orderpilot.llm.tokens").tag("user", user).tag("model", m).tag("operation", operation)
                .tag("type", "input").register(registry).increment(inputTokens);
        Counter.builder("orderpilot.llm.tokens").tag("user", user).tag("model", m).tag("operation", operation)
                .tag("type", "output").register(registry).increment(outputTokens);
        Counter.builder("orderpilot.llm.cost.usd").tag("user", user).tag("model", m).tag("operation", operation)
                .register(registry).increment(pricing.cost(m, inputTokens, outputTokens));
    }
}
