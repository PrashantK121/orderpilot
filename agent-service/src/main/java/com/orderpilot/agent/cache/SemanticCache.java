package com.orderpilot.agent.cache;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.orderpilot.agent.chat.ChatDtos.Source;

/**
 * Semantic cache for POLICY answers: "how long do I have to return a phone?" and
 * "what's the return window for electronics?" mean the same thing, so the second one is
 * answered from the cache without calling the LLM.
 *
 * Questions are matched by meaning (embeddings) in a separate pgvector table, "semantic_cache".
 * Only policy answers are cached: they are the same for every customer. Order answers are
 * personal and are never cached. The cache is cleared whenever the documents change.
 *
 * Why pgvector and not Redis: the embeddings and vector index already run in Postgres;
 * vector search in Redis needs Redis 8 / Redis Stack. Swapping the store is a small change.
 */
@Component
public class SemanticCache {

    private static final Logger log = LoggerFactory.getLogger(SemanticCache.class);
    private static final String TABLE = "semantic_cache";

    public record CachedAnswer(String answer, List<Source> sources) {
    }

    private final PgVectorStore store;
    private final JdbcTemplate jdbc;
    private final CacheProperties props;
    private final JsonMapper json;
    private final MeterRegistry meters;

    public SemanticCache(JdbcTemplate jdbc, EmbeddingModel embeddingModel, CacheProperties props, JsonMapper json,
                         MeterRegistry meters) throws Exception {
        this.jdbc = jdbc;
        this.props = props;
        this.json = json;
        this.meters = meters;
        // Not a Spring bean on purpose: a second VectorStore bean would replace the RAG store's auto-configuration
        this.store = PgVectorStore.builder(jdbc, embeddingModel)
                .vectorTableName(TABLE)
                .dimensions(768)
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(true)
                .build();
        this.store.afterPropertiesSet();   // creates the table and index if missing
    }

    public Optional<CachedAnswer> lookup(String question, String category) {
        if (!props.enabled()) {
            return Optional.empty();
        }
        try {
            long oldest = Instant.now().minus(props.ttl()).getEpochSecond();
            List<Document> hits = store.similaritySearch(SearchRequest.builder()
                    .query(question)
                    .topK(1)
                    .similarityThreshold(props.similarityThreshold())
                    .filterExpression("scope == '" + scope(category) + "' && cachedAt > " + oldest)
                    .build());
            if (hits == null || hits.isEmpty()) {
                count("miss");
                return Optional.empty();
            }
            Document hit = hits.getFirst();
            count("hit");
            log.info("Semantic cache hit (score {}) for: {}", hit.getScore(), question);
            Source[] sources = json.readValue(String.valueOf(hit.getMetadata().get("sources")), Source[].class);
            return Optional.of(new CachedAnswer(String.valueOf(hit.getMetadata().get("answer")), Arrays.asList(sources)));
        } catch (RuntimeException e) {
            log.warn("Semantic cache lookup failed, asking the model: {}", e.toString());
            count("error");
            return Optional.empty();
        }
    }

    public void store(String question, String category, String answer, List<Source> sources) {
        if (!props.enabled()) {
            return;
        }
        try {
            store.add(List.of(new Document(question, Map.of(
                    "answer", answer,
                    "sources", json.writeValueAsString(sources),
                    "scope", scope(category),
                    "cachedAt", Instant.now().getEpochSecond()))));
        } catch (RuntimeException e) {
            log.warn("Could not cache the answer: {}", e.toString());
        }
    }

    /** Documents changed: cached answers may be out of date. */
    public void clear() {
        try {
            int removed = jdbc.update("DELETE FROM " + TABLE);
            log.info("Semantic cache cleared ({} answers)", removed);
        } catch (RuntimeException e) {
            log.warn("Could not clear the semantic cache: {}", e.toString());
        }
    }

    private static String scope(String category) {
        return category == null || category.isBlank() ? "all" : category;
    }

    /** orderpilot_cache_requests_total{result="hit|miss|error"} */
    private void count(String result) {
        meters.counter("orderpilot.cache.requests", "result", result).increment();
    }
}
