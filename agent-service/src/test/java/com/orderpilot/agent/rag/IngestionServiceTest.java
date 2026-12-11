package com.orderpilot.agent.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

class IngestionServiceTest {

    private static final Encoding TOKEN_ENCODING = Encodings.newLazyEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    @Test
    void splitPageAddsTokenOverlapAndRetainsMetadata() {
        Document page = new Document("retrieval context ".repeat(1200), Map.of("page_number", 3));
        TokenTextSplitter splitter = TokenTextSplitter.builder().withChunkSize(400).build();

        List<Document> chunks = IngestionService.splitPageWithOverlap(page, splitter);

        assertTrue(chunks.size() > 1);
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(3, chunks.get(i).getMetadata().get("page_number"));
            if (i > 0) {
                String previousText = chunks.get(i - 1).getText();
                String expectedOverlap = trailingTokens(previousText, 50);
                assertTrue(chunks.get(i).getText().startsWith(expectedOverlap + " "));
            }
        }
    }

    private static String trailingTokens(String text, int tokenCount) {
        List<Integer> tokens = TOKEN_ENCODING.encode(text).boxed();
        int overlapStart = Math.max(0, tokens.size() - tokenCount);
        IntArrayList overlap = new IntArrayList(tokens.size() - overlapStart);
        tokens.subList(overlapStart, tokens.size()).forEach(overlap::add);
        return TOKEN_ENCODING.decode(overlap);
    }
}
