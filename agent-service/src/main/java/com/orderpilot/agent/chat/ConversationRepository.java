package com.orderpilot.agent.chat;

import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

/**
 * Conversation ownership. The first message claims the conversation id for the caller;
 * afterwards only that user can continue it, read its history or summarize it.
 * Someone else's conversation answers 404, exactly like a missing one.
 */
@Repository
public class ConversationRepository {

    private final JdbcClient jdbc;

    public ConversationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Before sending a message: claim a new id, or check the caller already owns it. */
    public void claimOrVerify(String conversationId, String owner) {
        // ON CONFLICT: safe when two pods receive the first message at the same time
        jdbc.sql("INSERT INTO conversations (id, owner) VALUES (:id, :owner) ON CONFLICT (id) DO NOTHING")
                .param("id", conversationId)
                .param("owner", owner)
                .update();
        verify(conversationId, owner);
    }

    /** Before reading: an unknown id is fine (empty history); someone else's is not. */
    public void verify(String conversationId, String owner) {
        Optional<String> current = jdbc.sql("SELECT owner FROM conversations WHERE id = :id")
                .param("id", conversationId)
                .query(String.class)
                .optional();
        if (current.isPresent() && !current.get().equals(owner)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found");
        }
    }
}
