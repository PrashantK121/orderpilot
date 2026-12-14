package com.orderpilot.agent.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;

import com.orderpilot.agent.chat.Caller;
import com.orderpilot.agent.chat.ChatService;

/**
 * LLM-as-judge evaluation of the RAG pipeline.
 * Needs: infra running, both sample PDFs uploaded, GROQ_API_KEY and GEMINI_API_KEY set.
 * Run:   mvn -pl agent-service test -Dsurefire.excludedGroups=none -Dgroups=eval
 */
@Tag("eval")
@SpringBootTest
class RagEvaluationTest {

    @Autowired ChatService chatService;
    @Autowired VectorStore vectorStore;
    @Autowired ChatClient.Builder chatClientBuilder;

    @Test
    void answersAreRelevantAndGrounded() throws Exception {
        var relevancy = new RelevancyEvaluator(chatClientBuilder);
        var factCheck = FactCheckingEvaluator.builder(chatClientBuilder).build();

        int relevant = 0;
        int grounded = 0;
        List<String> questions = loadQuestions();

        for (String q : questions) {
            // Fresh conversation per question so memory doesn't influence the result
            String answer = chatService.chat(new Caller("eval", "no-token"), UUID.randomUUID().toString(), q, null).answer();
            List<Document> context = vectorStore.similaritySearch(
                    SearchRequest.builder().query(q).topK(4).build());

            EvaluationRequest request = new EvaluationRequest(q, context, answer);
            EvaluationResponse r1 = relevancy.evaluate(request);
            EvaluationResponse r2 = factCheck.evaluate(request);
            if (r1.isPass()) relevant++;
            if (r2.isPass()) grounded++;

            System.out.printf("%n[%s|%s] %s%n  -> %s%n",
                    r1.isPass() ? "RELEVANT" : "not relevant",
                    r2.isPass() ? "GROUNDED" : "not grounded", q, answer.replace('\n', ' '));

            Thread.sleep(3000); // stay under free-tier rate limits
        }

        System.out.printf("%nRelevant: %d/%d, Grounded: %d/%d%n",
                relevant, questions.size(), grounded, questions.size());
        assertThat(relevant).as("relevant answers").isGreaterThanOrEqualTo(8);
        assertThat(grounded).as("grounded answers").isGreaterThanOrEqualTo(8);
    }

    private static List<String> loadQuestions() throws IOException {
        String text = new ClassPathResource("eval/questions.txt").getContentAsString(StandardCharsets.UTF_8);
        return text.lines().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#")).toList();
    }
}
