package com.orderpilot.agent.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;

/**
 * Chat memory for long conversations. Instead of dropping old messages (a sliding window loses
 * facts like the order number) or resending everything (cost grows with every turn):
 *
 *   when a conversation has more than maxMessages, the older ones are summarized by the small
 *   model into ONE message, and only the last keepRecent messages are kept word for word.
 *
 * The summary is stored as an assistant message starting with SUMMARY_PREFIX, in the same
 * Postgres table, so it survives restarts and any pod sees it. (The JDBC repository stores only
 * the text and type of a message, so the prefix is how a summary is recognized.)
 */
public class SummarizingChatMemory implements ChatMemory {

    private static final Logger log = LoggerFactory.getLogger(SummarizingChatMemory.class);

    public static final String SUMMARY_PREFIX = "Summary of the earlier conversation: ";

    private static final String SUMMARY_PROMPT = """
            Summarize this customer-support conversation for the assistant who will continue it.
            Keep every fact that may matter later: order numbers, items, amounts, dates, return reasons,
            decisions made, open questions and the customer's preferences. Drop greetings and small talk.
            Write at most 120 words, as plain sentences.
            """;

    private final ChatMemoryRepository repository;
    private final ChatClient summarizer;
    private final MemoryProperties props;
    private final MeterRegistry meters;

    public SummarizingChatMemory(ChatMemoryRepository repository, ChatClient summarizer, MemoryProperties props,
                                 MeterRegistry meters) {
        this.repository = repository;
        this.summarizer = summarizer;
        this.props = props;
        this.meters = meters;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        List<Message> all = new ArrayList<>(repository.findByConversationId(conversationId));
        all.addAll(messages);
        if (all.size() > props.maxMessages()) {
            all = compact(conversationId, all);
        }
        repository.saveAll(conversationId, all);
    }

    @Override
    public List<Message> get(String conversationId) {
        return repository.findByConversationId(conversationId);
    }

    @Override
    public void clear(String conversationId) {
        repository.deleteByConversationId(conversationId);
    }

    /** [old messages..., recent messages] -> [summary, recent messages]. Keeps everything if summarizing fails. */
    private List<Message> compact(String conversationId, List<Message> all) {
        int split = all.size() - props.keepRecent();
        List<Message> older = all.subList(0, split);
        List<Message> recent = all.subList(split, all.size());
        try {
            String transcript = older.stream()
                    .filter(m -> m.getText() != null && !m.getText().isBlank())
                    .map(m -> label(m) + ": " + m.getText())
                    .collect(Collectors.joining("\n"));
            String summary = summarizer.prompt().system(SUMMARY_PROMPT).user(transcript).call().content();
            List<Message> compacted = new ArrayList<>();
            compacted.add(AssistantMessage.builder().content(SUMMARY_PREFIX + summary).build());
            compacted.addAll(recent);
            meters.counter("orderpilot.memory.summaries").increment();
            log.info("Conversation {}: summarized {} older messages", conversationId, older.size());
            return compacted;
        } catch (RuntimeException e) {
            log.warn("Could not summarize conversation {}, keeping all messages: {}", conversationId, e.toString());
            return all;
        }
    }

    private static String label(Message m) {
        if (m.getMessageType() == MessageType.USER) {
            return "Customer";
        }
        return m.getText() != null && m.getText().startsWith(SUMMARY_PREFIX) ? "Earlier summary" : "Assistant";
    }
}
