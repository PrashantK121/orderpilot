package com.orderpilot.agent.workflow;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.constraints.Size;

import com.orderpilot.agent.chat.ChatDtos.Source;

/** Types used by the router and the refund workflow. */
public final class WorkflowModels {

    private WorkflowModels() {
    }

    // ---------- Router ----------

    public enum Intent { POLICY_QUESTION, ORDER_LOOKUP, RETURN_REQUEST, GENERAL }

    public enum ReturnReason { DAMAGED, WRONG_ITEM, CHANGED_MIND }

    /** Filled by the model (structured output). orderNumber and returnReason are null when not stated. */
    public record RouteDecision(Intent intent, String orderNumber, ReturnReason returnReason) {
    }

    // ---------- Workflow state ----------

    public static final class Status {
        public static final String AWAITING_CUSTOMER = "AWAITING_CUSTOMER";
        public static final String NOT_ELIGIBLE = "NOT_ELIGIBLE";
        public static final String CANCELLED = "CANCELLED";
        public static final String SUBMITTING = "SUBMITTING";
        public static final String PENDING_APPROVAL = "PENDING_APPROVAL";
        public static final String DECIDING = "DECIDING";
        public static final String APPROVED = "APPROVED";
        public static final String REJECTED = "REJECTED";
        public static final String FAILED = "FAILED";

        private Status() {
        }
    }

    /** One row of refund_workflows. */
    public record RefundWorkflowRecord(
            UUID id,
            String conversationId,
            String customerId,
            String orderNumber,
            String reason,
            String status,
            BigDecimal orderTotalInr,
            BigDecimal deductionInr,
            BigDecimal refundInr,
            boolean approvalRequired,
            String eligibility,
            String policyFiles,
            String decidedBy,
            String decisionNote,
            Instant createdAt,
            Instant updatedAt) {
    }

    // ---------- Order service (MCP) results, same JSON as order-mcp-server ----------

    @JsonIgnoreProperties(ignoreUnknown = true)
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReturnRequestResult(
            boolean created,
            UUID returnId,
            String orderNumber,
            String status,
            BigDecimal refundAmountInr,
            String message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReturnDecisionResult(
            boolean updated,
            String orderNumber,
            String status,
            BigDecimal refundAmountInr,
            String message) {
    }

    // ---------- API shapes ----------

    /** Shown under a chat message; the UI offers Confirm / Cancel while status is AWAITING_CUSTOMER. */
    public record RefundCard(
            UUID workflowId,
            String orderNumber,
            String status,
            BigDecimal refundInr,
            BigDecimal deductionInr,
            boolean approvalRequired) {

        static RefundCard of(RefundWorkflowRecord w) {
            return new RefundCard(w.id(), w.orderNumber(), w.status(), w.refundInr(), w.deductionInr(),
                    w.approvalRequired());
        }
    }

    /** Answer to Confirm / Cancel: the reply to show in the chat plus the updated card. */
    public record RefundActionResult(String reply, RefundCard refund) {
    }

    /** One row on the staff Approvals screen. */
    public record ApprovalItem(
            UUID workflowId,
            String customerId,
            String orderNumber,
            String reason,
            String status,
            BigDecimal orderTotalInr,
            BigDecimal deductionInr,
            BigDecimal refundInr,
            String eligibility,
            String policyFiles,
            String decidedBy,
            String decisionNote,
            Instant createdAt) {

        static ApprovalItem of(RefundWorkflowRecord w) {
            return new ApprovalItem(w.id(), w.customerId(), w.orderNumber(), w.reason(), w.status(),
                    w.orderTotalInr(), w.deductionInr(), w.refundInr(), w.eligibility(), w.policyFiles(),
                    w.decidedBy(), w.decisionNote(), w.createdAt());
        }
    }

    public record DecisionRequest(boolean approve, @Size(max = 500) String note) {
    }

    /** What the workflow tells the chat: the reply, its policy citations and the card (may be null). */
    public record WorkflowReply(String reply, List<Source> sources, RefundCard refund) {
    }
}
