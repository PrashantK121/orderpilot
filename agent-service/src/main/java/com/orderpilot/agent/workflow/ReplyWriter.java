package com.orderpilot.agent.workflow;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import com.orderpilot.agent.ai.UsageAdvisor;

/**
 * Evaluator–optimizer pattern: one call drafts the customer reply, a second call reviews it against
 * the facts, and the draft is rewritten with the reviewer's feedback until it passes (max 2 rewrites).
 * Catches invented amounts, missing information and promises the facts don't support.
 */
@Component
public class ReplyWriter {

    private static final Logger log = LoggerFactory.getLogger(ReplyWriter.class);

    private static final int MAX_REWRITES = 2;

    private static final String WRITER_PROMPT = """
            You write replies from OrderPilot, an online store's support assistant, to a customer.
            Use ONLY the facts given. Never invent amounts, dates, policies or promises.
            Friendly, plain language, at most 90 words, no headings. Write amounts as "1,400 INR".
            Include everything listed under MUST MENTION.
            """;

    private static final String REVIEWER_PROMPT = """
            You review a draft reply to a customer against the facts it must be based on.
            Approve it only if ALL of these are true:
            - every amount, order number and date in the draft appears in the facts
            - it promises nothing the facts do not say
            - it covers every point under MUST MENTION
            - it is polite and at most 90 words
            Otherwise list each problem as a short, concrete instruction for the writer.
            """;

    /** Structured output of the reviewer. */
    public record Review(boolean approved, List<String> issues) {
    }

    /** Writes on the large model (quality matters); reviews on the small one (cheap checking). */
    private final ChatClient writer;
    private final ChatClient reviewer;

    public ReplyWriter(ChatClient.Builder builder, @Qualifier("smallChatClient") ChatClient smallChatClient,
                       UsageAdvisor usage) {
        this.writer = builder.defaultAdvisors(usage).build();
        this.reviewer = smallChatClient;
    }

    /**
     * @param facts       what happened, as plain lines (amounts, status, policy excerpts)
     * @param mustMention points the reply must contain
     */
    public String write(String customerId, String facts, List<String> mustMention) {
        String brief = facts + "\n\nMUST MENTION:\n- " + String.join("\n- ", mustMention);

        String draft = writer.prompt().advisors(a -> a.param(UsageAdvisor.USER, customerId))
                .system(WRITER_PROMPT).user(brief).call().content();
        for (int round = 1; round <= MAX_REWRITES + 1; round++) {
            Review review = reviewer.prompt()
                    .advisors(a -> a.param(UsageAdvisor.USER, customerId))
                    .system(REVIEWER_PROMPT)
                    .user("FACTS:\n" + brief + "\n\nDRAFT:\n" + draft)
                    .call()
                    .entity(Review.class);
            if (review == null || review.approved()) {
                log.info("Reply approved after {} review(s)", round);
                return draft;
            }
            if (round > MAX_REWRITES) {
                break;
            }
            log.info("Reply review {} found issues: {}", round, review.issues());
            draft = writer.prompt()
                    .advisors(a -> a.param(UsageAdvisor.USER, customerId))
                    .system(WRITER_PROMPT)
                    .user(brief + "\n\nPREVIOUS DRAFT:\n" + draft
                            + "\n\nFIX THESE ISSUES:\n- " + String.join("\n- ", review.issues()))
                    .call()
                    .content();
        }
        log.warn("Reply still had issues after {} rewrites; sending the last draft", MAX_REWRITES);
        return draft;
    }
}
