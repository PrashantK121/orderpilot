package com.orderpilot.agent.chat;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.orderpilot.agent.workflow.WorkflowModels.RefundCard;

/** Request and response shapes for the chat API. */
public final class ChatDtos {

    private ChatDtos() {
    }

    /** UUID only: keeps ids short (the memory table uses VARCHAR(36)) and unguessable. */
    public static final String UUID_REGEX = "^[0-9a-fA-F-]{36}$";

    /** Lowercase words with dashes, e.g. "returns-policy". Also keeps filter expressions injection-safe. */
    public static final String CATEGORY_REGEX = "^[a-z][a-z-]{1,39}$";

    /**
     * category is optional: when set, retrieval only searches documents of that category.
     * Who is asking is NOT part of the request: it comes from the access token (see Caller).
     */
    public record ChatRequest(
            @NotBlank @Pattern(regexp = UUID_REGEX) String conversationId,
            @NotBlank @Size(max = 4000) String message,
            @Pattern(regexp = CATEGORY_REGEX) String category) {
    }

    public record ChatAnswer(String conversationId, String answer, List<Source> sources) {
    }

    /**
     * One streamed piece of the answer, sent as JSON so spaces and newlines survive SSE.
     * - content: next piece of the answer text
     * - sources: citations (on the first answer chunk only)
     * - status:  what the agent is doing right now, e.g. "Checking the order…" (tool calls)
     * - error:   set on the final event when the answer failed
     * - refund:  a return the customer can Confirm or Cancel (refund workflow, Phase 6)
     */
    public record ChatChunk(String content, List<Source> sources, String status, String error, RefundCard refund) {

        public static ChatChunk text(String content, List<Source> sources) {
            return new ChatChunk(content, sources, null, null, null);
        }

        public static ChatChunk status(String status) {
            return new ChatChunk("", List.of(), status, null, null);
        }

        /** Last event of a failed stream: lets the UI stop waiting and show the problem. */
        public static ChatChunk error(String error) {
            return new ChatChunk("", List.of(), null, error, null);
        }

        /** The whole workflow reply in one event, with its citations and refund card. */
        public static ChatChunk workflow(String content, List<Source> sources, RefundCard refund) {
            return new ChatChunk(content, sources, null, null, refund);
        }
    }

    /** A retrieved chunk shown to the user as a citation. */
    public record Source(String documentId, String fileName, Integer page, Double score, String excerpt) {
    }

    public record HistoryMessage(String role, String content) {
    }

    public record SummaryRequest(@NotBlank @Pattern(regexp = UUID_REGEX) String conversationId) {
    }

    // ---- Structured output: the model fills this record, Spring AI maps the JSON ----

    public enum Category { ORDER_STATUS, REFUND, RETURN, PAYMENT, PRODUCT_QUESTION, OTHER }

    public enum Priority { LOW, MEDIUM, HIGH }

    public record TicketSummary(
            String title,
            Category category,
            Priority priority,
            String summary,
            List<String> nextSteps) {
    }
}
