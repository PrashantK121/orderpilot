package com.orderpilot.agent.ai;

import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.pricing.models: USD per 1 million input/output tokens, per model name. */
@ConfigurationProperties("app.pricing")
public record PricingProperties(Map<String, Price> models) {

    public record Price(double input, double output) {
    }

    /** Cost in USD; unknown models cost 0 (still counted in tokens). */
    public double cost(String model, long inputTokens, long outputTokens) {
        Price price = models == null || model == null ? null : models.get(model);
        if (price == null) {
            return 0;
        }
        return (inputTokens * price.input() + outputTokens * price.output()) / 1_000_000d;
    }
}
