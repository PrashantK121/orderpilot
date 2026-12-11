package com.orderpilot.agent.rag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import com.orderpilot.agent.storage.ObjectStorage;

/**
 * ETL pipeline: Extract (PDF pages) -> Transform (split into ~400-token chunks + metadata) -> Load (embed + pgvector).
 * Runs synchronously for now; Phase 8 moves it to a Kafka consumer.
 */
@Service
public class IngestionService {

    private static final int CHUNK_SIZE_TOKENS = 200;
    private static final int CHUNK_OVERLAP_TOKENS = 30;
    private static final Encoding TOKEN_ENCODING = Encodings.newLazyEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final VectorStore vectorStore;
    private final ObjectStorage storage;
    private final DocumentRepository repository;

    public IngestionService(VectorStore vectorStore, ObjectStorage storage, DocumentRepository repository) {
        this.vectorStore = vectorStore;
        this.storage = storage;
        this.repository = repository;
    }

    public DocumentRecord ingest(MultipartFile file, String category) throws IOException {
        String fileName = safeFileName(file.getOriginalFilename());
        if (file.isEmpty() || !fileName.toLowerCase().endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please upload a non-empty PDF file");
        }

        UUID id = UUID.randomUUID();
        String key = "documents/%s/%s".formatted(id, fileName);
        byte[] bytes = file.getBytes();

        // 1. Extract: one Document per PDF page (adds "page_number" metadata)
        List<Document> pages = new PagePdfDocumentReader(new NamedByteArrayResource(bytes, fileName)).get();

        // 2. Duplicate check on the TEXT, not the file name or bytes:
        //    catches renamed files and the same PDF exported again. Done before embedding, so no API cost.
        String contentHash = contentHash(pages);
        repository.findByContentHash(contentHash).ifPresent(existing -> {
            throw duplicate(existing);
        });

        // 3. Transform: split into chunks and tag every chunk with metadata used for filters and citations
        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(CHUNK_SIZE_TOKENS)
                .build();
        List<Document> chunks = new ArrayList<>();
        for (Document page : pages) {
            chunks.addAll(splitPageWithOverlap(page, splitter));
        }
        if (chunks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "No text found in the PDF (scanned images need OCR)");
        }
        Map<String, Object> tags = Map.of(
                "documentId", id.toString(),
                "fileName", fileName,
                "category", category);
        chunks.forEach(c -> c.getMetadata().putAll(tags));

        // 4. Claim the document row FIRST. The unique index on content_hash means that if two pods
        //    get the same upload at the same moment, only one insert wins; the other gets a 409.
        DocumentRecord record = new DocumentRecord(
                id, fileName, category, key, contentHash, bytes.length, chunks.size(), OffsetDateTime.now());
        try {
            repository.insert(record);
        } catch (DuplicateKeyException e) {
            throw repository.findByContentHash(contentHash)
                    .map(IngestionService::duplicate)
                    .orElseThrow(() -> e);
        }

        // 5. Load: keep the original file, then embed + store the chunks. Undo everything on failure.
        try {
            storage.put(key, bytes, "application/pdf");
            vectorStore.add(chunks);
        } catch (RuntimeException e) {
            vectorStore.delete("documentId == '" + id + "'");
            storage.delete(key);
            repository.delete(id);
            throw e;
        }

        log.info("Ingested {} ({} pages, {} chunks)", fileName, pages.size(), chunks.size());
        return record;
    }

    public List<DocumentRecord> list() {
        return repository.findAll();
    }

    public void delete(UUID id) {
        DocumentRecord record = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        // Metadata filter delete: removes every chunk of this document
        vectorStore.delete("documentId == '" + id + "'");
        storage.delete(record.storageKey());
        repository.delete(id);
    }

    // ---------------------------------------------------------------------------------------

    static List<Document> splitPageWithOverlap(Document page, TokenTextSplitter splitter) {
        List<Document> pageChunks = splitter.apply(List.of(page));
        List<Document> overlappingChunks = new ArrayList<>(pageChunks.size());
        for (int i = 0; i < pageChunks.size(); i++) {
            Document chunk = pageChunks.get(i);
            if (i > 0) {
                String previousText = pageChunks.get(i - 1).getText();
                String overlap = trailingTokens(previousText, CHUNK_OVERLAP_TOKENS);
                chunk = chunk.mutate().text(overlap + " " + chunk.getText()).build();
            }
            overlappingChunks.add(chunk);
        }
        return overlappingChunks;
    }

    private static String trailingTokens(String text, int tokenCount) {
        List<Integer> tokens = TOKEN_ENCODING.encode(text).boxed();
        int overlapStart = Math.max(0, tokens.size() - tokenCount);
        IntArrayList overlap = new IntArrayList(tokens.size() - overlapStart);
        tokens.subList(overlapStart, tokens.size()).forEach(overlap::add);
        return TOKEN_ENCODING.decode(overlap);
    }

    /** SHA-256 of the document text with whitespace normalised, so layout-only differences don't matter. */
    static String contentHash(List<Document> pages) {
        String text = pages.stream()
                .map(p -> p.getText() == null ? "" : p.getText())
                .collect(Collectors.joining("\n"))
                .replaceAll("\\s+", " ")
                .strip();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is always available on the JVM
        }
    }

    private static ResponseStatusException duplicate(DocumentRecord existing) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "This content is already uploaded as \"%s\" (%s). Delete it first to upload a new copy."
                        .formatted(existing.fileName(), existing.category()));
    }

    private static String safeFileName(String original) {
        String name = StringUtils.getFilename(original == null ? "" : original);
        return name == null ? "" : name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** PagePdfDocumentReader reads the file name from the Resource. */
    private static final class NamedByteArrayResource extends ByteArrayResource {
        private final String fileName;

        NamedByteArrayResource(byte[] bytes, String fileName) {
            super(bytes);
            this.fileName = fileName;
        }

        @Override
        public String getFilename() {
            return fileName;
        }
    }
}
