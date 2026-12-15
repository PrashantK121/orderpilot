package com.orderpilot.agent.chat;

import java.util.ArrayList;
import java.util.Arrays;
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
import com.orderpilot.agent.ai.UsageAdvisor;
import com.orderpilot.agent.cache.SemanticCache;
import com.orderpilot.agent.cache.SemanticCache.CachedAnswer;
import com.orderpilot.agent.chat.ChatDtos.Source;
import com.orderpilot.agent.chat.ChatDtos.TicketSummary;
import com.orderpilot.agent.tools.DateTimeTools;
import com.orderpilot.agent.tools.ToolActivity;
import com.orderpilot.agent.workflow.IntentRouter;
import com.orderpilot.agent.workflow.RefundWorkflow;
import com.orderpilot.agent.workflow.WorkflowModels.RouteDecision;
import com.orderpilot.agent.workflow.WorkflowModels.WorkflowReply;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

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

    /**
     * Phase 6 routing: one client per path, each with only what that path needs.
     *   policyClient  memory + RAG                    (policy questions)
     *   ordersClient  memory + read-only order tools  (order lookups)
     *   generalClient memory only                     (greetings, anything else)
     *   supportClient memory + RAG + read-only tools  (fallback when routing fails; blocking /api/chat)
     * Returns go to the refund workflow. No chat client can CREATE a return any more:
     * that write happens only when the customer presses Confirm.
     */
    private final ChatClient supportClient;
    private final ChatClient policyClient;
    private final ChatClient ordersClient;
    private final ChatClient generalClient;

    /** Tools the chat agent must never call itself (writes and staff-only tools). */
    private static final List<String> WORKFLOW_ONLY_TOOLS = List.of("create_return_request", "admin_decide_return");

    /** A plain client for internal tasks (like summaries): no memory, no tools. */
    private final ChatClient utilityClient;

    private final ChatMemory chatMemory;
    private final IntentRouter router;
    private final SemanticCache semanticCache;
    private final RefundWorkflow refundWorkflow;

    public ChatService(ChatClient.Builder builder,
                       ChatMemory chatMemory,
                       RetrievalAugmentationAdvisor ragAdvisor,
                       List<ToolCallbackProvider> mcpToolProviders,
                       IntentRouter router,
                       RefundWorkflow refundWorkflow,
                       UsageAdvisor usageAdvisor,
                       SemanticCache semanticCache) {
        this.semanticCache = semanticCache;
        this.chatMemory = chatMemory;
        this.router = router;
        this.refundWorkflow = refundWorkflow;
        this.utilityClient = builder.build();

        // Remote tools (from every configured MCP server) + local tools, each wrapped for status events
        List<ToolCallback> tools = new ArrayList<>();
        mcpToolProviders.forEach(p -> tools.addAll(List.of(p.getToolCallbacks())));
        tools.addAll(List.of(MethodToolCallbackProvider.builder()
                .toolObjects(new DateTimeTools())
                .build()
                .getToolCallbacks()));
        ToolCallback[] readTools = Arrays.stream(ToolActivity.observe(tools.toArray(ToolCallback[]::new)))
                .filter(t -> !WORKFLOW_ONLY_TOOLS.contains(t.getToolDefinition().name()))
                .toArray(ToolCallback[]::new);
        log.info("Chat agent tools: {}", Arrays.stream(readTools).map(t -> t.getToolDefinition().name()).toList());

        ChatClient base = utilityClient.mutate()
                .defaultSystem(SYSTEM_PROMPT)
                // Groq rejects the "reasoning_content" field that Spring AI otherwise sends back on
                // assistant messages during the tool-calling loop (reasoning models like gpt-oss).
                // Provider-specific: remove this if you move to a provider that needs the replay (e.g. DeepSeek).
                // Spring AI 2.0: ChatClient takes the options builder (not built options)
                .defaultOptions(OpenAiChatOptions.builder()
                        .replayReasoningContent(false))
                .build();
        // Order matters: memory runs first and saves the ORIGINAL question;
        // RAG then adds the retrieved context only to this request's prompt.
        MessageChatMemoryAdvisor memory = MessageChatMemoryAdvisor.builder(chatMemory).build();
        SimpleLoggerAdvisor logger = new SimpleLoggerAdvisor();
        // usageAdvisor: counts each user's tokens for the daily budget (Phase 7)

        this.supportClient = base.mutate().defaultAdvisors(usageAdvisor, memory, ragAdvisor, logger).defaultToolCallbacks(readTools).build();
        this.policyClient = base.mutate().defaultAdvisors(usageAdvisor, memory, ragAdvisor, logger).build();
        this.ordersClient = base.mutate().defaultAdvisors(usageAdvisor, memory, logger).defaultToolCallbacks(readTools).build();
        this.generalClient = base.mutate().defaultAdvisors(usageAdvisor, memory, logger).build();
    }

    /** Blocking call: whole answer plus the sources it was based on. */
    public ChatAnswer chat(Caller caller, String conversationId, String message, String category) {
        ChatClientResponse response = request(supportClient, caller, conversationId, message, category, name -> { })
                .call()
                .chatClientResponse();
        return new ChatAnswer(conversationId, textOf(response), sourcesOf(response));
    }

    /**
     * Streaming call: route the message first (one small LLM call), then run the matching path.
     */
    public Flux<ChatChunk> stream(Caller caller, String conversationId, String message, String category) {
        return Mono.fromCallable(() -> java.util.Optional.ofNullable(
                        router.route(caller.customerId(), conversationId, message)))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(route -> {
                    RouteDecision r = route.orElse(null);
                    if (r == null || r.intent() == null) {
                        return streamAgent(supportClient, caller, conversationId, message, category);
                    }
                    return switch (r.intent()) {
                        case RETURN_REQUEST -> streamWorkflow(caller, conversationId, message, r);
                        case ORDER_LOOKUP -> streamAgent(ordersClient, caller, conversationId, message, null);
                        case POLICY_QUESTION -> streamPolicy(caller, conversationId, message, category);
                        case GENERAL -> streamAgent(generalClient, caller, conversationId, message, null);
                    };
                })
                .onErrorResume(e -> {
                    log.warn("Chat failed for conversation {}: {}", conversationId, e.toString());
                    return Flux.just(ChatChunk.error(userMessageFor(e)));
                });
    }

    /**
     * Policy questions go through the semantic cache first (Phase 7b). Policy answers are the same
     * for every customer, so a cached answer is safe to reuse. Only grounded answers (with sources)
     * are cached, never "I don't know" or failed answers.
     */
    private Flux<ChatChunk> streamPolicy(Caller caller, String conversationId, String message, String category) {
        java.util.Optional<CachedAnswer> cached = semanticCache.lookup(message, category);
        if (cached.isPresent()) {
            CachedAnswer hit = cached.get();
            // Keep the conversation complete, as if the model had answered
            chatMemory.add(conversationId, List.of(
                    org.springframework.ai.chat.messages.UserMessage.builder().text(message).build(),
                    org.springframework.ai.chat.messages.AssistantMessage.builder().content(hit.answer()).build()));
            return Flux.just(ChatChunk.status("Answered from cache"), ChatChunk.text(hit.answer(), hit.sources()));
        }
        StringBuilder answer = new StringBuilder();
        List<Source> sources = new ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        return streamAgent(policyClient, caller, conversationId, message, category)
                .doOnNext(chunk -> {
                    if (chunk.error() != null) {
                        failed.set(true);
                    }
                    if (chunk.content() != null) {
                        answer.append(chunk.content());
                    }
                    if (chunk.sources() != null && !chunk.sources().isEmpty() && sources.isEmpty()) {
                        sources.addAll(chunk.sources());
                    }
                })
                .doOnComplete(() -> {
                    if (!failed.get() && !sources.isEmpty() && !answer.toString().isBlank()) {
                        // Embedding call: off the streaming thread
                        Schedulers.boundedElastic().schedule(() ->
                                semanticCache.store(message, category, answer.toString(), List.copyOf(sources)));
                    }
                });
    }

    /** The refund workflow: status events while it works, then the reply with its Confirm/Cancel card. */
    private Flux<ChatChunk> streamWorkflow(Caller caller, String conversationId, String message, RouteDecision route) {
        return Flux.<ChatChunk>create(sink -> {
            WorkflowReply reply = refundWorkflow.start(caller, conversationId, message, route,
                    status -> sink.next(ChatChunk.status(status)));
            sink.next(ChatChunk.workflow(reply.reply(), reply.sources(), reply.refund()));
            sink.complete();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * An agent path. Two streams are merged into one SSE response:
     * - tool status events ("Checking the order…"), pushed by the tool wrapper while tools run
     * - the answer itself: sources first, then the text token by token
     */
    private Flux<ChatChunk> streamAgent(ChatClient client, Caller caller, String conversationId, String message,
                                        String category) {
        Sinks.Many<ChatChunk> toolEvents = Sinks.many().unicast().onBackpressureBuffer();
        Consumer<String> onToolStart = toolName ->
                toolEvents.tryEmitNext(ChatChunk.status(ToolActivity.label(toolName)));

        AtomicBoolean sourcesSent = new AtomicBoolean(false);
        Flux<ChatChunk> answer = request(client, caller, conversationId, message, category, onToolStart)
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

    private ChatClient.ChatClientRequestSpec request(ChatClient client, Caller caller, String conversationId,
                                                     String message, String category, Consumer<String> onToolStart) {
        return client.prompt()
                .system(s -> s.param("customerId", caller.customerId()))
                .user(message)
                .advisors(params(conversationId, category))
                .advisors(a -> a.param(UsageAdvisor.USER, caller.customerId()))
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
        if (text.contains("TimeoutException") || text.toLowerCase().contains("timeout")) {
            return "The assistant took too long to answer. Please try again.";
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
                .map(Sources::of)
                .toList();
    }
}
