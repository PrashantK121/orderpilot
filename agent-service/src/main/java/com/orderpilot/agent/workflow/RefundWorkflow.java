package com.orderpilot.agent.workflow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.orderpilot.agent.chat.Caller;
import com.orderpilot.agent.chat.Sources;
import com.orderpilot.agent.notify.Notification;
import com.orderpilot.agent.notify.NotificationHub;
import com.orderpilot.agent.rag.RagProperties;
import com.orderpilot.agent.workflow.WorkflowModels.ApprovalItem;
import com.orderpilot.agent.workflow.WorkflowModels.DecisionRequest;
import com.orderpilot.agent.workflow.WorkflowModels.RefundActionResult;
import com.orderpilot.agent.workflow.WorkflowModels.RefundCard;
import com.orderpilot.agent.workflow.WorkflowModels.RefundWorkflowRecord;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnDecisionResult;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnPreview;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnReason;
import com.orderpilot.agent.workflow.WorkflowModels.ReturnRequestResult;
import com.orderpilot.agent.workflow.WorkflowModels.RouteDecision;
import com.orderpilot.agent.workflow.WorkflowModels.Status;
import com.orderpilot.agent.workflow.WorkflowModels.WorkflowReply;

/**
 * Refund workflow. The STEPS are fixed code; the LLM is used only where language is needed
 * (routing before this, and writing the replies).
 *
 *   start      orchestrator-workers: order check (MCP) and policy check (RAG) run in parallel,
 *              then code decides: NOT_ELIGIBLE, or AWAITING_CUSTOMER (Confirm / Cancel buttons)
 *   confirm    the customer presses Confirm: create the return (MCP, customer's token)
 *              -> APPROVED, or PENDING_APPROVAL when the refund is above the limit
 *   decide     human in the loop: staff approve or reject on the Approvals screen (MCP, staff token),
 *              then the workflow resumes and tells the customer in their conversation
 *
 * Every state is in Postgres (refund_workflows), so a waiting workflow survives restarts
 * and any pod can continue it.
 */
@Service
public class RefundWorkflow {

    private static final Logger log = LoggerFactory.getLogger(RefundWorkflow.class);

    private static final String POLICY_CATEGORY = "returns-policy";

    private final OrderMcpClient orders;
    private final VectorStore vectorStore;
    private final RagProperties rag;
    private final ReplyWriter writer;
    private final RefundWorkflowRepository workflows;
    private final ChatMemory chatMemory;
    private final NotificationHub notifications;

    public RefundWorkflow(OrderMcpClient orders, VectorStore vectorStore, RagProperties rag, ReplyWriter writer,
                          RefundWorkflowRepository workflows, ChatMemory chatMemory, NotificationHub notifications) {
        this.notifications = notifications;
        this.orders = orders;
        this.vectorStore = vectorStore;
        this.rag = rag;
        this.writer = writer;
        this.workflows = workflows;
        this.chatMemory = chatMemory;
    }

    // =========================== 1. Start (from the chat) ===========================

    public WorkflowReply start(Caller caller, String conversationId, String message, RouteDecision route,
                               Consumer<String> status) {
        String orderNumber = normalise(route.orderNumber());
        ReturnReason reason = route.returnReason();

        // Missing details: ask (fixed text, no LLM needed). The router picks them up from the next message.
        if (orderNumber == null) {
            return remember(conversationId, message, new WorkflowReply(
                    "I can help with that. Which order would you like to return? Please share the order number (for example OP-1043).",
                    List.of(), null));
        }
        if (reason == null) {
            return remember(conversationId, message, new WorkflowReply(
                    "Sure. Why are you returning order " + orderNumber + "? Is the item damaged, is it the wrong item, or have you changed your mind?",
                    List.of(), null));
        }

        // Workers, in parallel: the order service decides eligibility; RAG finds the policy text to cite
        status.accept("Checking order " + orderNumber + "…");
        status.accept("Checking the returns policy…");
        ReturnPreview preview;
        List<Document> policy;
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ReturnPreview> orderCheck = workers.submit(
                    () -> orders.previewReturn(caller.accessToken(), orderNumber, reason));
            Future<List<Document>> policyCheck = workers.submit(() -> policyDocuments(reason));
            preview = orderCheck.get();
            policy = policyCheck.get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException re ? re : new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }

        // Decide (code, not the model)
        workflows.cancelOpen(caller.customerId(), orderNumber);
        RefundWorkflowRecord w = new RefundWorkflowRecord(
                UUID.randomUUID(), conversationId, caller.customerId(), orderNumber, reason.name(),
                preview.eligible() ? Status.AWAITING_CUSTOMER : Status.NOT_ELIGIBLE,
                preview.orderTotalInr(), preview.deductionInr(), preview.refundAmountInr(),
                preview.approvalRequired(), preview.message(), fileNames(policy),
                null, null, null, null);
        workflows.insert(w);
        log.info("Refund workflow {} for {} {}: {}", w.id(), orderNumber, reason, w.status());

        status.accept("Writing the reply…");
        List<String> must = new ArrayList<>();
        String fallback;
        if (preview.eligible()) {
            must.add("the refund amount: " + inr(preview.refundAmountInr()));
            if (preview.deductionInr() != null && preview.deductionInr().signum() > 0) {
                must.add("the deduction of " + inr(preview.deductionInr()) + " and why: " + preview.deductionReason());
            }
            if (preview.approvalRequired()) {
                must.add("after submitting, a staff member will review this refund because it is above the approval limit");
            }
            must.add("ask the customer to press Confirm to submit the return, or Cancel");
            fallback = "Order %s can be returned. Your refund would be %s. Press Confirm to submit the return, or Cancel."
                    .formatted(orderNumber, inr(preview.refundAmountInr()));
        } else {
            must.add("the return is not possible, and why: " + preview.message());
            fallback = "Sorry, order %s can't be returned: %s".formatted(orderNumber, preview.message());
        }
        String reply = reply(w.customerId(), facts(w, policy), must, fallback);

        return remember(conversationId, message, new WorkflowReply(
                reply, policy.stream().map(Sources::of).toList(), RefundCard.of(w)));
    }

    // =========================== 2. Customer: Confirm / Cancel ===========================

    public RefundActionResult confirm(Caller caller, UUID id) {
        RefundWorkflowRecord w = owned(caller, id);
        if (!workflows.transition(id, Status.AWAITING_CUSTOMER, Status.SUBMITTING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This return was already handled.");
        }
        try {
            ReturnRequestResult result = orders.createReturn(caller.accessToken(), w.orderNumber(),
                    ReturnReason.valueOf(w.reason()), w.deductionInr());
            String next = switch (result.status()) {
                case "APPROVED" -> Status.APPROVED;
                case "PENDING_APPROVAL" -> Status.PENDING_APPROVAL;
                default -> Status.FAILED;   // REFUSED, CONFIRMATION_REQUIRED (rules changed meanwhile)
            };
            workflows.transition(id, Status.SUBMITTING, next);
            log.info("Refund workflow {} submitted: {}", id, next);

            List<String> must = switch (next) {
                case Status.APPROVED -> List.of("the return is approved, with a refund of " + inr(result.refundAmountInr()),
                        "what happens next, as the order service says: " + result.message());
                case Status.PENDING_APPROVAL -> List.of("the return request is submitted",
                        "a staff member will review the refund of " + inr(result.refundAmountInr())
                                + " because it is above the approval limit",
                        "the decision will appear in this chat");
                default -> List.of("the return could not be submitted, and why: " + result.message());
            };
            String fallback = switch (next) {
                case Status.APPROVED -> "Your return for %s is approved. %s".formatted(w.orderNumber(), result.message());
                case Status.PENDING_APPROVAL -> "Your return for %s is submitted. Our team will review the refund and the decision will appear here."
                        .formatted(w.orderNumber());
                default -> "Sorry, the return for %s could not be submitted: %s".formatted(w.orderNumber(), result.message());
            };
            String reply = reply(w.customerId(), facts(w, List.of()) + "\nResult: " + result.message(), must, fallback);
            remember(w.conversationId(), "Confirm the return of " + w.orderNumber(), reply);
            return new RefundActionResult(reply, cardWithStatus(w, next));
        } catch (RuntimeException e) {
            workflows.transition(id, Status.SUBMITTING, Status.AWAITING_CUSTOMER);   // let them try again
            throw e;
        }
    }

    public RefundActionResult cancel(Caller caller, UUID id) {
        RefundWorkflowRecord w = owned(caller, id);
        if (!workflows.transition(id, Status.AWAITING_CUSTOMER, Status.CANCELLED)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This return was already handled.");
        }
        String reply = "Okay, I have not submitted the return for %s. Is there anything else I can help with?"
                .formatted(w.orderNumber());
        remember(w.conversationId(), "Cancel the return of " + w.orderNumber(), reply);
        return new RefundActionResult(reply, cardWithStatus(w, Status.CANCELLED));
    }

    // =========================== 3. Staff: approvals (human in the loop) ===========================

    public List<ApprovalItem> pendingApprovals() {
        return workflows.findByStatus(List.of(Status.PENDING_APPROVAL)).stream().map(ApprovalItem::of).toList();
    }

    public ApprovalItem decide(Jwt staff, UUID id, DecisionRequest decision) {
        RefundWorkflowRecord w = workflows.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found"));
        if (!workflows.transition(id, Status.PENDING_APPROVAL, Status.DECIDING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This refund was already decided.");
        }
        try {
            // The staff member's own token: the MCP server checks ADMIN + returns.approve and records who decided
            ReturnDecisionResult result = orders.decideReturn(staff.getTokenValue(), w.orderNumber(),
                    decision.approve(), decision.note());
            if (!result.updated()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, result.message());
            }
            String next = decision.approve() ? Status.APPROVED : Status.REJECTED;
            workflows.recordDecision(id, next, staff.getSubject(), decision.note());
            log.info("Refund workflow {} {} by {}", id, next, staff.getSubject());

            // Resume: tell the customer, in their own conversation
            String note = decision.note() == null || decision.note().isBlank() ? null : decision.note().strip();
            List<String> must = new ArrayList<>();
            must.add(decision.approve()
                    ? "our team approved the refund of " + inr(w.refundInr()) + " for order " + w.orderNumber()
                    : "our team could not approve the refund for order " + w.orderNumber());
            if (note != null) {
                must.add("the team's note: " + note);
            }
            String fallback = decision.approve()
                    ? "Good news: your refund of %s for order %s is approved.".formatted(inr(w.refundInr()), w.orderNumber())
                    : "Sorry, our team could not approve the refund for order %s.%s"
                            .formatted(w.orderNumber(), note == null ? "" : " Note: " + note);
            String reply = reply(w.customerId(), facts(w, List.of()) + "\nStaff decision: " + next
                    + (note == null ? "" : "\nStaff note: " + note), must, fallback);
            chatMemory.add(w.conversationId(), List.of(assistant(reply)));
            // Push it to the customer's open chat right away (any pod, via Redis)
            notifications.publish(new Notification("REFUND_DECIDED", w.customerId(), w.conversationId(),
                    reply, cardWithStatus(w, next)));

            return ApprovalItem.of(workflows.findById(id).orElseThrow());
        } catch (RuntimeException e) {
            workflows.transition(id, Status.DECIDING, Status.PENDING_APPROVAL);
            throw e;
        }
    }

    // =========================== helpers ===========================

    /** RAG worker: the returns policy passages for this reason (any category if none are tagged). */
    private List<Document> policyDocuments(ReturnReason reason) {
        String query = "Return and refund policy for " + reasonText(reason)
                + ": return window, deductions and refund amount";
        SearchRequest.Builder search = SearchRequest.builder()
                .query(query)
                .topK(3)
                .similarityThreshold(rag.similarityThreshold());
        List<Document> docs = vectorStore.similaritySearch(
                search.filterExpression("category == '" + POLICY_CATEGORY + "'").build());
        if (docs == null || docs.isEmpty()) {
            docs = vectorStore.similaritySearch(SearchRequest.builder()
                    .query(query).topK(3).similarityThreshold(rag.similarityThreshold()).build());
        }
        return docs == null ? List.of() : docs;
    }

    /** The facts the writer may use, and the reviewer checks against. */
    private static String facts(RefundWorkflowRecord w, List<Document> policy) {
        StringBuilder f = new StringBuilder()
                .append("Order: ").append(w.orderNumber())
                .append(" (order total ").append(inr(w.orderTotalInr())).append(")\n")
                .append("Return reason: ").append(reasonText(ReturnReason.valueOf(w.reason()))).append('\n')
                .append("Order service check: ").append(w.eligibility()).append('\n');
        if (w.refundInr() != null) {
            f.append("Refund: ").append(inr(w.refundInr()))
                    .append(", deduction: ").append(inr(w.deductionInr())).append('\n')
                    .append("Staff approval needed: ").append(w.approvalRequired() ? "yes" : "no").append('\n');
        }
        if (!policy.isEmpty()) {
            f.append("Policy excerpts:\n");
            policy.forEach(d -> f.append("- ").append(excerpt(d.getText())).append('\n'));
        }
        return f.toString();
    }

    /** Evaluator–optimizer, with a fixed fallback so an LLM hiccup never blocks the workflow. */
    private String reply(String customerId, String facts, List<String> must, String fallback) {
        try {
            String text = writer.write(customerId, facts, must);
            return text == null || text.isBlank() ? fallback : text.strip();
        } catch (RuntimeException e) {
            log.warn("Reply writer failed, using the fixed reply: {}", e.toString());
            return fallback;
        }
    }

    private RefundWorkflowRecord owned(Caller caller, UUID id) {
        return workflows.findById(id)
                .filter(w -> w.customerId().equals(caller.customerId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Return not found"));
    }

    private WorkflowReply remember(String conversationId, String userText, WorkflowReply reply) {
        remember(conversationId, userText, reply.reply());
        return reply;
    }

    /** Keeps the conversation complete, so the chat agent and history see what happened. */
    private void remember(String conversationId, String userText, String reply) {
        List<Message> messages = List.of(UserMessage.builder().text(userText).build(), assistant(reply));
        chatMemory.add(conversationId, messages);
    }

    private static AssistantMessage assistant(String text) {
        return AssistantMessage.builder().content(text).build();
    }

    private static RefundCard cardWithStatus(RefundWorkflowRecord w, String status) {
        return new RefundCard(w.id(), w.orderNumber(), status, w.refundInr(), w.deductionInr(), w.approvalRequired());
    }

    private static String fileNames(List<Document> docs) {
        return docs.stream()
                .map(d -> String.valueOf(d.getMetadata().getOrDefault("fileName", "")))
                .filter(s -> !s.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
    }

    private static String normalise(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            return null;
        }
        String n = orderNumber.strip().toUpperCase(Locale.ROOT);
        return n.matches("OP-\\d{3,10}") ? n : null;
    }

    private static String reasonText(ReturnReason reason) {
        return switch (reason) {
            case DAMAGED -> "a damaged item";
            case WRONG_ITEM -> "a wrong item";
            case CHANGED_MIND -> "a change of mind";
        };
    }

    private static String inr(BigDecimal amount) {
        return amount == null ? "0 INR" : String.format(Locale.ENGLISH, "%,.2f INR", amount);
    }

    private static String excerpt(String text) {
        String t = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }
}
