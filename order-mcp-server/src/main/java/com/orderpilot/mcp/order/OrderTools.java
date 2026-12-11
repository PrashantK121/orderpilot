package com.orderpilot.mcp.order;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;


import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.orderpilot.mcp.order.OrderModels.OrderDetails;
import com.orderpilot.mcp.order.OrderModels.OrderSummary;
import com.orderpilot.mcp.order.OrderModels.ReturnReason;
import com.orderpilot.mcp.order.OrderModels.ReturnRequestResult;

/**
 * MCP tools. Each @McpTool method becomes a tool; Spring AI builds its JSON schema
 * from the method parameters and @McpToolParam descriptions.
 *
 * Phase 5 note: customerId is a parameter only for now. Once OAuth is in place the customer
 * comes from the access token, so the model can never ask for another customer's orders.
 */
@Component
public class OrderTools {

    private final OrderRepository orders;
    private final ReturnPolicy returnPolicy;

    public OrderTools(OrderRepository orders, ReturnPolicy returnPolicy) {
        this.orders = orders;
        this.returnPolicy = returnPolicy;
    }

    @McpTool(name = "get_order_status",
            description = "Get the status, delivery date, carrier, tracking number and items of one order.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true))
    public OrderDetails getOrderStatus(
            @McpToolParam(description = "Order number, for example OP-1042", required = true) String orderNumber) {
        return orders.findByNumber(normalise(orderNumber))
                .orElseThrow(() -> new IllegalArgumentException("No order found with number " + orderNumber));
    }

    @McpTool(name = "list_customer_orders",
            description = "List a customer's orders, newest first.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true))
    public List<OrderSummary> listCustomerOrders(
            @McpToolParam(description = "Customer id, for example ravi", required = true) String customerId) {
        return orders.findByCustomer(customerId.strip().toLowerCase());
    }

    @McpTool(name = "create_return_request",
            description = """
                    Create a return request for a delivered order. Checks the return policy (return window,
                    damage reporting window) and calculates the refund. Only call this after the customer
                    has clearly asked to return the order and given the reason.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    @Transactional
    public ReturnRequestResult createReturnRequest(
            @McpToolParam(description = "Order number, for example OP-1043", required = true) String orderNumber,
            @McpToolParam(description = "Why the item is returned: DAMAGED, WRONG_ITEM or CHANGED_MIND",
                    required = true) ReturnReason reason,
            @McpToolParam(description = "Optional extra details from the customer", required = false) String details) {

        String number = normalise(orderNumber);
        OrderDetails order = orders.findByNumber(number).orElse(null);
        if (order == null) {
            return ReturnRequestResult.refused(number, "No order found with number " + number + ".");
        }
        if (orders.returnExists(number)) {
            return ReturnRequestResult.refused(number, "A return request already exists for this order.");
        }

        var refusal = returnPolicy.refusalReason(order, reason, LocalDate.now());
        if (refusal.isPresent()) {
            return ReturnRequestResult.refused(number, refusal.get());
        }

        UUID id = UUID.randomUUID();
        var refund = returnPolicy.refundAmount(order, reason);
        orders.insertReturn(id, number, reason, details, refund);
        return new ReturnRequestResult(true, id, number, "REQUESTED", refund,
                "Return request created. A prepaid return label will be emailed within 24 hours.");
    }

    private static String normalise(String orderNumber) {
        return orderNumber == null ? "" : orderNumber.strip().toUpperCase();
    }
}
