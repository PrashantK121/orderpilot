package com.orderpilot.agent.rag;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentRepository {

    private final JdbcClient jdbc;

    public DocumentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Throws DuplicateKeyException if a document with the same content_hash already exists. */
    public void insert(DocumentRecord d) {
        jdbc.sql("""
                INSERT INTO documents (id, file_name, category, storage_key, content_hash, size_bytes, chunk_count, uploaded_at)
                VALUES (:id, :fileName, :category, :storageKey, :contentHash, :sizeBytes, :chunkCount, :uploadedAt)
                """)
                .paramSource(d)
                .update();
    }

    public List<DocumentRecord> findAll() {
        return jdbc.sql("SELECT * FROM documents ORDER BY uploaded_at DESC")
                .query(DocumentRecord.class)
                .list();
    }

    public Optional<DocumentRecord> findById(UUID id) {
        return jdbc.sql("SELECT * FROM documents WHERE id = :id")
                .param("id", id)
                .query(DocumentRecord.class)
                .optional();
    }

    public Optional<DocumentRecord> findByContentHash(String contentHash) {
        return jdbc.sql("SELECT * FROM documents WHERE content_hash = :hash")
                .param("hash", contentHash)
                .query(DocumentRecord.class)
                .optional();
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM documents WHERE id = :id").param("id", id).update();
    }
}
