package com.orderpilot.mcp.order;


import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

/**
 * MCP resources: read-only data a client can attach as context (tools are actions the model calls;
 * resources are data the user or app chooses to include).
 */
@Component
public class OrderResources {

    private final OrderRepository orders;
    private final ReturnPolicy returnPolicy;
    private final JsonMapper json;

    public OrderResources(OrderRepository orders, ReturnPolicy returnPolicy, JsonMapper json) {
        this.orders = orders;
        this.returnPolicy = returnPolicy;
        this.json = json;
    }

    /** Resource template: one URI per order, e.g. order://OP-1042 */
    @McpResource(uri = "order://{orderNumber}",
            name = "Order details",
            description = "Full details of one order as JSON",
            mimeType = "application/json")
    public String order(String orderNumber) {
        return orders.findByNumber(orderNumber.strip().toUpperCase())
                .map(json::writeValueAsString)
                .orElse("{\"error\":\"Order not found\"}");
    }

    /** Static resource: the rules the server enforces, so a client can show or reason about them. */
    @McpResource(uri = "policy://returns",
            name = "Return rules",
            description = "The return rules enforced by create_return_request",
            mimeType = "text/plain")
    public String returnRules() {
        // Built from the app_rules table, so it always matches what create_return_request enforces
        return returnPolicy.describe();
    }
}
