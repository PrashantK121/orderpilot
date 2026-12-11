package com.orderpilot.mcp.order;

import org.springframework.ai.mcp.annotation.McpArg;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.stereotype.Component;

/**
 * MCP prompts: reusable prompt templates a client can offer to the user (e.g. as a slash command).
 */
@Component
public class OrderPrompts {

    @McpPrompt(name = "investigate_order",
            description = "Investigate a customer's problem with an order and suggest next steps")
    public String investigateOrder(
            @McpArg(name = "orderNumber", description = "Order number, for example OP-1042", required = true)
            String orderNumber,
            @McpArg(name = "problem", description = "What the customer says is wrong", required = false)
            String problem) {
        return """
                A customer needs help with order %s.%s
                1. Call get_order_status for this order.
                2. Explain the current status in one or two sentences.
                3. If a return is appropriate under the rules in policy://returns, say which reason applies
                   and ask the customer to confirm before calling create_return_request.
                """.formatted(orderNumber,
                problem == null || problem.isBlank() ? "" : " They say: \"" + problem + "\".");
    }
}
