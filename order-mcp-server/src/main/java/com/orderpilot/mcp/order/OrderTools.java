package com.orderpilot.mcp.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.orderpilot.mcp.order.OrderModels.OrderDetails;
import com.orderpilot.mcp.order.OrderModels.ReturnDecisionResult;
import com.orderpilot.mcp.order.OrderModels.OrderSummary;
import com.orderpilot.mcp.order.OrderModels.ReturnPreview;
import com.orderpilot.mcp.order.OrderModels.ReturnReason;
import com.orderpilot.mcp.order.OrderModels.ReturnRequestResult;
import com.orderpilot.mcp.security.CurrentCustomer;

/**
 * MCP tools. Each @McpTool method becomes a tool; Spring AI builds its JSON schema
 * from the method parameters and @McpToolParam descriptions.
 *
 * Returns are a two-step flow enforced HERE, not just in the agent's prompt:
 *   1. preview_return         -> eligibility, refund and any deduction (no changes)
 *   2. create_return_request  -> refused with CONFIRMATION_REQUIRED unless the customer's accepted
 *                                deduction matches the current deduction exactly
 *
 * Security (Phase 5):
 *   - each tool needs a scope in the caller's token (@PreAuthorize): orders.read or orders.write
 *   - the customer is the token's subject, never a parameter, and every order is checked to belong
 *     to that customer. Someone else's order looks exactly like a missing one (no information leak).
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
    @PreAuthorize("hasAuthority('SCOPE_orders.read')")
    public OrderDetails getOrderStatus(
            @McpToolParam(description = "Order number, for example OP-1042", required = true) String orderNumber) {
        return ownedOrder(normalise(orderNumber))
                .orElseThrow(() -> new IllegalArgumentException("No order found with number " + orderNumber));
    }

    @McpTool(name = "list_customer_orders",
            description = "List the signed-in customer's orders, newest first.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true))
    @PreAuthorize("hasAuthority('SCOPE_orders.read')")
    public List<OrderSummary> listCustomerOrders() {
        return orders.findByCustomer(CurrentCustomer.id());
    }

    @McpTool(name = "preview_return",
            description = """
                    Check whether an order can be returned for a reason and what the customer would get back:
                    refund amount and any deduction (e.g. return shipping fee). Changes nothing.
                    Always call this before create_return_request and tell the customer the result.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true))
    @PreAuthorize("hasAuthority('SCOPE_orders.read')")
    public ReturnPreview previewReturn(
            @McpToolParam(description = "Order number, for example OP-1043", required = true) String orderNumber,
            @McpToolParam(description = "Why the item is returned: DAMAGED, WRONG_ITEM or CHANGED_MIND",
                    required = true) ReturnReason reason) {

        String number = normalise(orderNumber);
        OrderDetails order = ownedOrder(number).orElse(null);
        Optional<String> refusal = refusal(order, number, reason);
        if (refusal.isPresent()) {
            return new ReturnPreview(false, number, reason, order == null ? null : order.totalInr(),
                    null, null, null, false, false, refusal.get());
        }

        BigDecimal deduction = returnPolicy.deduction(reason);
        BigDecimal refund = returnPolicy.refundAmount(order, reason);
        boolean mustAccept = deduction.signum() > 0;
        boolean approval = returnPolicy.approvalRequired(refund);
        String message = mustAccept
                ? "Eligible. %s INR will be deducted (%s), so the refund is %s INR. The customer must accept this deduction before the return is created."
                        .formatted(deduction, returnPolicy.deductionReason(reason), refund)
                : "Eligible. Full refund of %s INR, nothing is deducted.".formatted(refund);
        if (approval) {
            message += " This refund is above the approval limit, so a staff member must approve it after it is submitted.";
        }
        return new ReturnPreview(true, number, reason, order.totalInr(), deduction,
                returnPolicy.deductionReason(reason), refund, mustAccept, approval, message);
    }

    @McpTool(name = "create_return_request",
            description = """
                    Create a return request. Only call this after preview_return, after telling the customer the
                    refund and any deduction, and after the customer has explicitly agreed.
                    If preview_return showed a deduction, pass that exact amount in acceptedDeductionInr;
                    otherwise the request is refused with status CONFIRMATION_REQUIRED.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    @PreAuthorize("hasAuthority('SCOPE_orders.write')")
    @Transactional
    public ReturnRequestResult createReturnRequest(
            @McpToolParam(description = "Order number, for example OP-1043", required = true) String orderNumber,
            @McpToolParam(description = "Why the item is returned: DAMAGED, WRONG_ITEM or CHANGED_MIND",
                    required = true) ReturnReason reason,
            @McpToolParam(description = "The deduction in INR the customer explicitly accepted (from preview_return). "
                    + "Use 0 when there is no deduction.", required = false) BigDecimal acceptedDeductionInr,
            @McpToolParam(description = "Optional extra details from the customer", required = false) String details) {

        String number = normalise(orderNumber);
        OrderDetails order = ownedOrder(number).orElse(null);
        Optional<String> refusal = refusal(order, number, reason);
        if (refusal.isPresent()) {
            return ReturnRequestResult.refused(number, refusal.get());
        }

        // Consent check: a deduction must have been accepted, and for the CURRENT amount
        // (protects against the fee changing between preview and confirmation).
        BigDecimal deduction = returnPolicy.deduction(reason);
        if (deduction.signum() > 0
                && (acceptedDeductionInr == null || acceptedDeductionInr.compareTo(deduction) != 0)) {
            return ReturnRequestResult.confirmationRequired(number,
                    "Not created. The customer has not accepted the %s INR deduction (%s). Tell them the refund would be %s INR and ask whether to proceed."
                            .formatted(deduction, returnPolicy.deductionReason(reason),
                                    returnPolicy.refundAmount(order, reason)));
        }

        UUID id = UUID.randomUUID();
        BigDecimal refund = returnPolicy.refundAmount(order, reason);
        // Human in the loop: large refunds wait for a staff decision (admin_decide_return)
        if (returnPolicy.approvalRequired(refund)) {
            orders.insertReturn(id, number, reason, details, refund, "PENDING_APPROVAL");
            return new ReturnRequestResult(true, id, number, "PENDING_APPROVAL", refund,
                    "Return request created. The refund is above the approval limit and will be reviewed by our team.");
        }
        orders.insertReturn(id, number, reason, details, refund, "APPROVED");
        return new ReturnRequestResult(true, id, number, "APPROVED", refund,
                "Return approved. A prepaid return label will be emailed within 24 hours.");
    }

    /**
     * Staff only: approve or reject a return that is waiting for approval.
     * Needs the ADMIN role AND the returns.approve scope. Not given to the chat agent;
     * agent-service calls it from the Approvals screen with the staff member's own token.
     */
    @McpTool(name = "admin_decide_return",
            description = "Staff only. Approve or reject a return request that is waiting for approval.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('SCOPE_returns.approve')")
    @Transactional
    public ReturnDecisionResult decideReturn(
            @McpToolParam(description = "Order number of the return, for example OP-1043", required = true) String orderNumber,
            @McpToolParam(description = "true to approve the refund, false to reject it", required = true) boolean approve,
            @McpToolParam(description = "Reason for the decision, shown to the customer", required = false) String note) {

        String number = normalise(orderNumber);
        String status = approve ? "APPROVED" : "REJECTED";
        return orders.decideReturn(number, status, CurrentCustomer.id(), note)
                .map(refund -> new ReturnDecisionResult(true, number, status, refund, "Return " + status.toLowerCase() + "."))
                .orElseGet(() -> new ReturnDecisionResult(false, number, null, null,
                        "No return waiting for approval for order " + number + " (already decided?)."));
    }

    // ---------------------------------------------------------------------------------------

    /** Shared eligibility checks for preview and create. Empty = allowed. */
    private Optional<String> refusal(OrderDetails order, String number, ReturnReason reason) {
        if (order == null) {
            return Optional.of("No order found with number " + number + ".");
        }
        if (orders.returnExists(number)) {
            return Optional.of("A return request already exists for this order.");
        }
        return returnPolicy.refusalReason(order, reason, LocalDate.now());
    }

    /** The order, only if it belongs to the signed-in customer. */
    private Optional<OrderDetails> ownedOrder(String number) {
        String customer = CurrentCustomer.id();
        return orders.findByNumber(number).filter(o -> customer.equals(o.customerId()));
    }

    private static String normalise(String orderNumber) {
        return orderNumber == null ? "" : orderNumber.strip().toUpperCase();
    }
}
