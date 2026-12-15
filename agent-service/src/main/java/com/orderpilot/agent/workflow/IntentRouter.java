package com.orderpilot.agent.workflow;

import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Component;

import com.orderpilot.agent.ai.UsageAdvisor;
import com.orderpilot.agent.workflow.WorkflowModels.RouteDecision;

/**
 * Routing pattern: one small, cheap LLM call classifies the message, then fixed code sends it
 * to the right path. Each path gets only what it needs (policy: RAG; orders: read-only tools;
 * returns: the workflow), which is cheaper, more predictable and safer than one agent with everything.
 */
@Component
public class IntentRouter {

    private static final Logger log = LoggerFactory.getLogger(IntentRouter.class);

    private static final String ROUTER_PROMPT = """
            You classify the LATEST customer message in an online store's support chat.
            Intents:
            - POLICY_QUESTION: general questions about store policies (returns, refunds, shipping, payments),
              not about one of the customer's own orders.
            - ORDER_LOOKUP: status, tracking, delivery, items or a list of the customer's own orders,
              or only asking WHETHER an order could be returned.
            - RETURN_REQUEST: the customer wants to return an item or get a refund for an order,
              including replies that add the order number or the reason to a return they asked for.
            - GENERAL: greetings, thanks, questions about the assistant or the customer, anything else.
            Also extract, only when the conversation clearly states them:
            - orderNumber, like OP-1043 (otherwise null)
            - returnReason: DAMAGED, WRONG_ITEM or CHANGED_MIND (otherwise null)
            """;

    private static final int HISTORY_MESSAGES = 6;

    private final ChatClient router;
    private final ChatMemory chatMemory;

    /** Phase 7 model routing: classification runs on the small, cheap model. */
    public IntentRouter(@Qualifier("smallChatClient") ChatClient smallChatClient, ChatMemory chatMemory) {
        this.router = smallChatClient;
        this.chatMemory = chatMemory;
    }

    /** Never throws: returns null when classification fails, and the caller uses the full agent instead. */
    public RouteDecision route(String customerId, String conversationId, String message) {
        try {
            RouteDecision decision = router.prompt()
                    .advisors(a -> a.param(UsageAdvisor.USER, customerId))
                    .system(ROUTER_PROMPT)
                    .user(u -> u.text("""
                                    Recent conversation:
                                    {history}

                                    Latest customer message:
                                    {message}""")
                            .param("history", recentHistory(conversationId))
                            .param("message", message))
                    .call()
                    .entity(RouteDecision.class);
            log.info("Route for conversation {}: {}", conversationId, decision);
            return decision;
        } catch (RuntimeException e) {
            log.warn("Routing failed, using the full agent: {}", e.toString());
            return null;
        }
    }

    /** The last few turns, so "it arrived broken" can be linked to the order mentioned before. */
    private String recentHistory(String conversationId) {
        List<Message> messages = chatMemory.get(conversationId).stream()
                .filter(m -> m.getMessageType() == MessageType.USER || m.getMessageType() == MessageType.ASSISTANT)
                .toList();
        List<Message> recent = messages.subList(Math.max(0, messages.size() - HISTORY_MESSAGES), messages.size());
        if (recent.isEmpty()) {
            return "(none)";
        }
        return recent.stream()
                .map(m -> (m.getMessageType() == MessageType.USER ? "Customer: " : "Assistant: ") + m.getText())
                .collect(Collectors.joining("\n"));
    }
}
