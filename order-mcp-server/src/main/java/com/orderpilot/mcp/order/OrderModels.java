package com.orderpilot.mcp.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Records returned by the MCP tools. Spring AI turns them into JSON for the model. */
public final class OrderModels {

    private OrderModels() {
    }

    public record OrderItem(String sku, String name, int quantity, BigDecimal priceInr) {
    }

    public record OrderDetails(
            String orderNumber,
            String customerId,
            String status,
            String productCategory,
            BigDecimal totalInr,
            LocalDate placedOn,
            LocalDate deliveredOn,
            String carrier,
            String trackingNumber,
            List<OrderItem> items) {
    }

    public record OrderSummary(String orderNumber, String status, BigDecimal totalInr, LocalDate placedOn) {
    }

    public enum ReturnReason { DAMAGED, WRONG_ITEM, CHANGED_MIND }

    /**
     * What a return WOULD look like, without creating it. The agent shows this to the customer
     * (refund amount and any deduction) before asking for confirmation.
     */
    public record ReturnPreview(
            boolean eligible,
            String orderNumber,
            ReturnReason reason,
            BigDecimal orderTotalInr,
            BigDecimal deductionInr,
            String deductionReason,
            BigDecimal refundAmountInr,
            boolean deductionMustBeAccepted,
            boolean approvalRequired,
            String message) {
    }

    /**
     * Result of a return request (never an exception for business rules). status is one of:
     * APPROVED (created, refund approved), PENDING_APPROVAL (created, waits for staff),
     * REFUSED (not allowed), CONFIRMATION_REQUIRED (deduction not accepted yet).
     */
    public record ReturnRequestResult(
            boolean created,
            UUID returnId,
            String orderNumber,
            String status,
            BigDecimal refundAmountInr,
            String message) {

        static ReturnRequestResult refused(String orderNumber, String message) {
            return new ReturnRequestResult(false, null, orderNumber, "REFUSED", null, message);
        }

        static ReturnRequestResult confirmationRequired(String orderNumber, String message) {
            return new ReturnRequestResult(false, null, orderNumber, "CONFIRMATION_REQUIRED", null, message);
        }
    }

    /** Staff decision on a return. updated=false when it was not waiting for approval (already decided). */
    public record ReturnDecisionResult(
            boolean updated,
            String orderNumber,
            String status,
            BigDecimal refundAmountInr,
            String message) {
    }
}
