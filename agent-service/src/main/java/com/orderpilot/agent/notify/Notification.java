package com.orderpilot.agent.notify;

import com.orderpilot.agent.workflow.WorkflowModels.RefundCard;

/**
 * A message pushed to one user's open browser tabs.
 * type: REFUND_DECIDED (more types can be added later).
 */
public record Notification(String type, String customerId, String conversationId, String message, RefundCard refund) {
}
