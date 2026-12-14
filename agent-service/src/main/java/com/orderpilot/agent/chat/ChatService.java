package com.orderpilot.agent.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import com.orderpilot.agent.chat.ChatDtos.ChatAnswer;
import com.orderpilot.agent.chat.ChatDtos.ChatChunk;
import com.orderpilot.agent.chat.ChatDtos.HistoryMessage;
import com.orderpilot.agent.chat.ChatDtos.Source;
import com.orderpilot.agent.chat.ChatDtos.TicketSummary;
import com.orderpilot.agent.tools.DateTimeTools;
import com.orderpilot.agent.tools.ToolActivity;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** {customerId} is filled per request from the signed-in user's access token. */
    private static final String SYSTEM_PROMPT = """
            You are OrderPilot, the support assistant for an online store.
            The signed-in customer's id is: {customerId}

            General:
            - Be friendly, short and specific. Use plain language.
            - Never invent order numbers, prices, dates or policies.

            Store policies (returns, refunds, shipping):
            - Answer ONLY from the context provided with the question. If the context does not
              contain the answer, say you don't know and suggest contacting support.

            Orders (use the tools):
            - Use get_order_status for a specific order and list_customer_orders to find the customer's orders.
            - Only discuss orders that belong to the signed-in customer. If the customer id is "unknown",
              ask the customer to sign in first.

            Returns (follow these steps in order):
            1. Confirm the order number and the reason (DAMAGED, WRONG_ITEM or CHANGED_MIND) with the customer.
            2. Call preview_return. If it is not eligible, explain its message and stop.
            3. Tell the customer the refund amount. If deductionInr is more than 0, state the deduction and
               its reason clearly and ask: "Do you want to go ahead with this deduction?"
               Wait for the customer's answer. Do not call create_return_request in the same turn.
            4. Only if the customer clearly agrees, call create_return_request with acceptedDeductionInr set to
               the deduction from preview_return (0 when there is none).
               If the customer declines, do NOT create the return; offer other help instead.
            5. If create_return_request returns CONFIRMATION_REQUIRED or REFUSED, explain its message.
               Never promise a refund the tool did not create.
            """;

    /** The customer-facing agent: system prompt + memory + RAG + tools + logging. */
    private final ChatClient supportClient;

    /** A plain client for internal tasks (like summaries): no memory, no tools. */
    private final ChatClient utilityClient;

    private final ChatMemory chatMemory;

    public ChatService(ChatClient.Builder builder,
                       ChatMemory chatMemory,
                       RetrievalAugmentationAdvisor ragAdvisor,
                       List<ToolCallbackProvider> mcpToolProviders) {
        this.chatMemory = chatMemory;
        this.utilityClient = builder.build();

        // Remote tools (from every configured MCP server) + local tools, each wrapped for status events
        List<ToolCallback> tools = new ArrayList<>();
        mcpToolProviders.forEach(p -> tools.addAll(List.of(p.getToolCallbacks())));
        tools.addAll(List.of(MethodToolCallbackProvider.builder()
                .toolObjects(new DateTimeTools())
                .build()
                .getToolCallbacks()));
        ToolCallback[] observed = ToolActivity.observe(tools.toArray(ToolCallback[]::new));
        log.info("Agent tools: {}", tools.stream().map(t -> t.getToolDefinition().name()).toList());

        this.supportClient = utilityClient.mutate()
                .defaultSystem(SYSTEM_PROMPT)
                // Order matters: memory runs first and saves the ORIGINAL question;
                // RAG then adds the retrieved context only to this request's prompt.
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        ragAdvisor,
                        new SimpleLoggerAdvisor())
                .defaultToolCallbacks(observed)
                // Groq rejects the "reasoning_content" field that Spring AI otherwise sends back on
                // assistant messages during the tool-calling loop (reasoning models like gpt-oss).
                // Provider-specific: remove this if you move to a provider that needs the replay (e.g. DeepSeek).
                .defaultOptions(OpenAiChatOptions.builder()
                        .replayReasoningContent(false))
                .build();
    }

    /** Blocking call: whole answer plus the sources it was based on. */
    public ChatAnswer chat(Caller caller, String conversationId, String message, String category) {
        ChatClientResponse response = request(caller, conversationId, message, category, name -> { })
                .call()
                .chatClientResponse();
        return new ChatAnswer(conversationId, textOf(response), sourcesOf(response));
    }

    /**
     * Streaming call. Two streams are merged into one SSE response:
     * - tool status events ("Checking the order…"), pushed by the tool wrapper while tools run
     * - the answer itself: sources first, then the text token by token
     */
    public Flux<ChatChunk> stream(Caller caller, String conversationId, String message, String category) {
        Sinks.Many<ChatChunk> toolEvents = Sinks.many().unicast().onBackpressureBuffer();
        Consumer<String> onToolStart = toolName ->
                toolEvents.tryEmitNext(ChatChunk.status(ToolActivity.label(toolName)));

        AtomicBoolean sourcesSent = new AtomicBoolean(false);
        Flux<ChatChunk> answer = request(caller, conversationId, message, category, onToolStart)
                .stream()
                .chatClientResponse()
                .map(r -> ChatChunk.text(
                        textOf(r),
                        sourcesSent.compareAndSet(false, true) ? sourcesOf(r) : List.of()))
                .filter(c -> !c.content().isEmpty() || !c.sources().isEmpty())
                // Never leave the client waiting: turn any failure into a final "error" event.
                // (Without this, the error happens after the SSE response has started, Spring can't
                //  write an error body any more, and the browser keeps waiting.)
                .onErrorResume(e -> {
                    log.warn("Chat stream failed for conversation {}: {}", conversationId, e.toString());
                    return Flux.just(ChatChunk.error(userMessageFor(e)));
                })
                .doFinally(signal -> toolEvents.tryEmitComplete());

        return Flux.merge(toolEvents.asFlux(), answer);
    }

    /** The visible conversation (user + assistant turns), read back from Postgres. */
    public List<HistoryMessage> history(String conversationId) {
        return chatMemory.get(conversationId).stream()
                .filter(m -> m.getMessageType() == MessageType.USER
                        || m.getMessageType() == MessageType.ASSISTANT)
                .filter(m -> StringUtils.hasText(m.getText()))
                .map(m -> new HistoryMessage(
                        m.getMessageType() == MessageType.USER ? "user" : "assistant",
                        m.getText()))
                .toList();
    }

    /** Structured output: turn the conversation into a typed TicketSummary record. */
    public TicketSummary summarize(String conversationId) {
        String transcript = history(conversationId).stream()
                .map(m -> m.role() + ": " + m.content())
                .collect(Collectors.joining("\n"));

        if (transcript.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Conversation is empty");
        }

        return utilityClient.prompt()
                .system("You turn customer support chats into concise support tickets.")
                .user(u -> u.text("Create a support ticket from this conversation:\n\n{transcript}")
                        .param("transcript", transcript))
                .call()
                .entity(TicketSummary.class);
    }

    // ---------------------------------------------------------------------------------------

    private ChatClient.ChatClientRequestSpec request(Caller caller, String conversationId, String message,
                                                     String category, Consumer<String> onToolStart) {
        return supportClient.prompt()
                .system(s -> s.param("customerId", caller.customerId()))
                .user(message)
                .advisors(params(conversationId, category))
                // Both entries are taken out by ToolActivity; the token becomes the MCP Authorization header
                .toolContext(Map.of(
                        ToolActivity.LISTENER_KEY, onToolStart,
                        ToolActivity.USER_TOKEN_KEY, caller.accessToken()));
    }

    /** A short, safe message for the UI; details stay in the log. */
    private static String userMessageFor(Throwable e) {
        String text = String.valueOf(e.getMessage()) + " " + String.valueOf(e.getCause());
        if (text.contains("Failed to call a function") || text.contains("tool_use_failed")) {
            return "The assistant had trouble using one of its tools. Please send your message again.";
        }
        if (text.contains("429") || text.toLowerCase().contains("rate limit")) {
            return "The assistant is busy right now (rate limit). Please try again in a few seconds.";
        }
        return "Something went wrong while answering. Please try again.";
    }

    /** Per-request advisor parameters: which conversation, and an optional metadata filter for retrieval. */
    private static Consumer<ChatClient.AdvisorSpec> params(String conversationId, String category) {
        return a -> {
            a.param(ChatMemory.CONVERSATION_ID, conversationId);
            if (StringUtils.hasText(category)) {
                // category is validated by CATEGORY_REGEX, so it is safe inside the expression
                a.param(VectorStoreDocumentRetriever.FILTER_EXPRESSION, "category == '" + category + "'");
            }
        };
    }

    private static String textOf(ChatClientResponse r) {
        ChatResponse cr = r.chatResponse();
        if (cr == null || cr.getResult() == null || cr.getResult().getOutput() == null) {
            return "";
        }
        String text = cr.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    /** RetrievalAugmentationAdvisor puts the retrieved documents in the advisor context. */
    private static List<Source> sourcesOf(ChatClientResponse r) {
        Object docs = r.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        if (docs == null && r.chatResponse() != null) {
            docs = r.chatResponse().getMetadata().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        }
        if (!(docs instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(Document.class::isInstance)
                .map(Document.class::cast)
                .map(ChatService::toSource)
                .toList();
    }

    private static Source toSource(Document d) {
        var meta = d.getMetadata();
        Object page = meta.get("page_number");
        String text = d.getText() == null ? "" : d.getText().strip();
        return new Source(
                String.valueOf(meta.getOrDefault("documentId", "")),
                String.valueOf(meta.getOrDefault("fileName", "")),
                page instanceof Number n ? n.intValue() : null,
                d.getScore(),
                text.length() > 220 ? text.substring(0, 220) + "…" : text);
    }
}
