package com.orderpilot.agent.chat;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import com.orderpilot.agent.chat.ChatDtos.ChatAnswer;
import com.orderpilot.agent.chat.ChatDtos.ChatChunk;
import com.orderpilot.agent.chat.ChatDtos.HistoryMessage;
import com.orderpilot.agent.chat.ChatDtos.Source;
import com.orderpilot.agent.chat.ChatDtos.TicketSummary;

import reactor.core.publisher.Flux;

@Service
public class ChatService {

    private static final String SYSTEM_PROMPT = """
            You are OrderPilot, the support assistant for an online store.
            - Be friendly, short and specific. Use plain language.
            - For questions about store policies (returns, refunds, shipping), answer ONLY from the
              context provided with the question. If the context does not contain the answer,
              say you don't know and suggest contacting support. Never invent policies, prices or dates.
            - You cannot look up orders yet; if asked, explain that order lookup is coming soon.
            """;

    /** The customer-facing agent: system prompt + memory + RAG + logging. */
    private final ChatClient supportClient;

    /** A plain client for internal tasks (like summaries) that must NOT write to chat memory. */
    private final ChatClient utilityClient;

    private final ChatMemory chatMemory;

    public ChatService(ChatClient.Builder builder, ChatMemory chatMemory, RetrievalAugmentationAdvisor ragAdvisor) {
        this.chatMemory = chatMemory;
        this.utilityClient = builder.build();
        this.supportClient = utilityClient.mutate()
                .defaultSystem(SYSTEM_PROMPT)
                // Order matters: memory runs first and saves the ORIGINAL question;
                // RAG then adds the retrieved context only to this request's prompt.
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        ragAdvisor,
                        new SimpleLoggerAdvisor())
                .build();
    }

    /** Blocking call: whole answer plus the sources it was based on. */
    public ChatAnswer chat(String conversationId, String message, String category) {
        ChatClientResponse response = supportClient.prompt()
                .user(message)
                .advisors(params(conversationId, category))
                .call()
                .chatClientResponse();
        return new ChatAnswer(conversationId, textOf(response), sourcesOf(response));
    }

    /** Streaming call: the first chunk carries the sources, then the answer arrives token by token. */
    public Flux<ChatChunk> stream(String conversationId, String message, String category) {
        AtomicBoolean sourcesSent = new AtomicBoolean(false);
        return supportClient.prompt()
                .user(message)
                .advisors(params(conversationId, category))
                .stream()
                .chatClientResponse()
                .map(r -> new ChatChunk(
                        textOf(r),
                        sourcesSent.compareAndSet(false, true) ? sourcesOf(r) : List.of()))
                .filter(c -> !c.content().isEmpty() || !c.sources().isEmpty());
    }

    /** The visible conversation (user + assistant turns), read back from Postgres. */
    public List<HistoryMessage> history(String conversationId) {
        return chatMemory.get(conversationId).stream()
                .filter(m -> m.getMessageType() == MessageType.USER
                        || m.getMessageType() == MessageType.ASSISTANT)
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
