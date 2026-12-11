package com.orderpilot.agent.rag;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.preretrieval.query.transformation.RewriteQueryTransformer;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Modular RAG pipeline:
 *   1. Pre-retrieval:  rewrite the user's question into a better search query
 *   2. Retrieval:      similarity search in pgvector (optionally filtered by metadata)
 *   3. Augmentation:   add the retrieved chunks to the prompt
 *
 * The simpler alternative is QuestionAnswerAdvisor (one class, no query rewriting):
 *   QuestionAnswerAdvisor.builder(vectorStore)
 *       .searchRequest(SearchRequest.builder().topK(4).similarityThreshold(0.5).build())
 *       .build();
 */
@Configuration
public class RagConfig {

    @Bean
    public RetrievalAugmentationAdvisor ragAdvisor(VectorStore vectorStore,
                                                   ChatClient.Builder chatClientBuilder,
                                                   RagProperties props) {
        return RetrievalAugmentationAdvisor.builder()
                .queryTransformers(RewriteQueryTransformer.builder()
                        .chatClientBuilder(chatClientBuilder)
                        .build())
                .documentRetriever(VectorStoreDocumentRetriever.builder()
                        .vectorStore(vectorStore)
                        .topK(props.topK())
                        .similarityThreshold(props.similarityThreshold())
                        .build())
                .queryAugmenter(ContextualQueryAugmenter.builder()
                        // true = small talk ("hi") still works when no document matches
                        .allowEmptyContext(true)
                        .build())
                .build();
    }
}
