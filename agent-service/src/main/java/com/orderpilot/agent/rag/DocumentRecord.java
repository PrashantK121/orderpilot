package com.orderpilot.agent.rag;

import java.time.OffsetDateTime;
import java.util.UUID;

/** One uploaded document (row in the "documents" table). */
public record DocumentRecord(
        UUID id,
        String fileName,
        String category,
        String storageKey,
        String contentHash,
        long sizeBytes,
        int chunkCount,
        OffsetDateTime uploadedAt) {
}
