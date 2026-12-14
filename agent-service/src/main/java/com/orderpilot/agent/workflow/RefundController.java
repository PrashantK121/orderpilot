package com.orderpilot.agent.workflow;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.orderpilot.agent.chat.Caller;
import com.orderpilot.agent.workflow.WorkflowModels.ApprovalItem;
import com.orderpilot.agent.workflow.WorkflowModels.DecisionRequest;
import com.orderpilot.agent.workflow.WorkflowModels.RefundActionResult;

/**
 * Buttons instead of "yes"/"no" in the chat: a write action happens only on an explicit,
 * deterministic click by the owner, never because the model interpreted a message as consent.
 */
@RestController
public class RefundController {

    private final RefundWorkflow workflow;

    public RefundController(RefundWorkflow workflow) {
        this.workflow = workflow;
    }

    // ---- Customer (owner of the workflow) ----

    @PostMapping("/api/refunds/{id}/confirm")
    public RefundActionResult confirm(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return workflow.confirm(Caller.of(jwt), id);
    }

    @PostMapping("/api/refunds/{id}/cancel")
    public RefundActionResult cancel(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return workflow.cancel(Caller.of(jwt), id);
    }

    // ---- Staff (ADMIN role + returns.approve scope, see SecurityConfig) ----

    @GetMapping("/api/approvals")
    public List<ApprovalItem> pending() {
        return workflow.pendingApprovals();
    }

    @PostMapping("/api/approvals/{id}/decision")
    public ApprovalItem decide(@PathVariable UUID id, @Valid @RequestBody DecisionRequest decision,
                               @AuthenticationPrincipal Jwt jwt) {
        return workflow.decide(jwt, id, decision);
    }
}
