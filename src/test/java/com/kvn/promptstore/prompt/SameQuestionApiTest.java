package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Every answer to the same question, for "Asked 3 times · Compare answers": a retry ("Try again"), the same question in
 * another AI tool or workspace, or a prompt asked again later. The same question means the same words, whatever the
 * case and the spacing; a short one such as "continue" stands alone, since it means something else in every chat.
 */
class SameQuestionApiTest extends ApiTestSupport {

    private static final Instant NOW = Instant.parse("2026-12-06T04:00:00Z");
    private static final String QUESTION = "How do I retry a failed Kafka consumer?";

    private long chat(String workspace, String prompt, String response, String model, String source,
            Instant capturedAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", model);
        body.put("source", source);
        body.put("capturedAt", capturedAt.toString());
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult answers(long id) {
        MvcTestResult result = get("/api/prompts/{id}/answers", id);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> ids(MvcTestResult result) {
        List<Number> ids = list(result, "$.answers[*].id");
        return ids.stream().map(Number::longValue).toList();
    }

    @Test
    void everyAnswerToTheSameQuestionIsListedOldestFirstWhateverTheCaseAndSpacing() {
        long first = chat("alpha", QUESTION, "Seek back and poll again.", "gpt-5", "chatgpt",
                NOW.minus(Duration.ofHours(4)));
        long otherTool = chat("beta", "  how do I retry a FAILED\nKafka   consumer?\n", "Use a retry topic.",
                "claude-opus-5-5", "claude-code", NOW.minus(Duration.ofHours(3)));
        long spaced = chat("gamma", "How do I retry a failed Kafka consumer ?", "Commit only after the work is done.",
                "gemini-3-pro", "gemini", NOW.minus(Duration.ofHours(2)));
        long retry = chat("alpha", QUESTION, "Pause the partition, then resume it.", "gpt-5", "chatgpt",
                NOW.minus(Duration.ofHours(1)));
        chat("alpha", "How do I retry a failed Kafka producer?", "Seek back and poll again.", "gpt-5", "chatgpt", NOW);
        assertThat(mvc.put().uri("/api/prompts/{id}/star", retry).exchange()).hasStatusOk();

        MvcTestResult result = answers(otherTool);

        assertThat(readLong(result, "$.total")).isEqualTo(4);
        assertThat(ids(result)).containsExactly(first, otherTool, spaced, retry);
        assertThat(list(result, "$.answers[*].workspace")).containsExactly("alpha", "beta", "gamma", "alpha");
        assertThat(list(result, "$.answers[*].model")).containsExactly("gpt-5", "claude-opus-5-5", "gemini-3-pro",
                "gpt-5");
        assertThat(list(result, "$.answers[*].source")).containsExactly("chatgpt", "claude-code", "gemini", "chatgpt");
        assertThat(list(result, "$.answers[*].createdAt")).containsExactly(NOW.minus(Duration.ofHours(4)).toString(),
                NOW.minus(Duration.ofHours(3)).toString(), NOW.minus(Duration.ofHours(2)).toString(),
                NOW.minus(Duration.ofHours(1)).toString());
        assertThat(value(result, "$.answers[0].starredAt")).isNull();
        assertThat(value(result, "$.answers[3].starredAt")).isNotNull();
        assertThat(readLong(result, "$.answers[1].workspaceId"))
                .isEqualTo(readLong(get("/api/prompts/{id}", otherTool), "$.workspaceId"));
        assertThat(ids(answers(first))).containsExactly(first, otherTool, spaced, retry);
    }

    @Test
    void aShortQuestionSuchAsContinueStandsAlone() {
        long a = chat("alpha", "continue", "Step two: write the test.", "gpt-5", "chatgpt", NOW.minusSeconds(60));
        chat("alpha", "continue", "Done: everything is pushed.", "gpt-5", "chatgpt", NOW);
        // 15 and 16 characters besides the spaces
        long fifteen = chat("alpha", "Explain this, pls", "One.", "gpt-5", "chatgpt", NOW.minusSeconds(60));
        chat("beta", "Explain this, pls", "Two.", "gpt-5", "chatgpt", NOW);
        long sixteen = chat("alpha", "Explain  this, pls!", "Three.", "gpt-5", "chatgpt", NOW.minusSeconds(60));
        long sixteenAgain = chat("beta", "explain this,pls!", "Four.", "gpt-5", "chatgpt", NOW);

        MvcTestResult alone = answers(a);
        assertThat(readLong(alone, "$.total")).isEqualTo(1);
        assertThat(ids(alone)).containsExactly(a);
        assertThat(ids(answers(fifteen))).containsExactly(fifteen);
        assertThat(ids(answers(sixteen))).containsExactly(sixteen, sixteenAgain);
    }

    @Test
    void aQuestionAskedVeryOftenListsItsNewestAnswersAndTheChatItself() {
        List<Map<String, Object>> items = new ArrayList<>();
        int asked = PromptRepository.SAME_QUESTION_LIMIT + 5;
        for (int i = 0; i < asked; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("workspace", "alpha");
            item.put("prompt", "Feature loop: research, then build one feature");
            item.put("response", "Run " + i);
            item.put("capturedAt", NOW.minus(Duration.ofHours(asked - i)).toString());
            items.add(item);
        }
        assertThat(postJson("/api/prompts/bulk", Map.of("items", items))).hasStatusOk();
        List<Long> all = jdbc.sql("select id from prompt_entry order by created_at").query(Long.class).list();

        MvcTestResult result = answers(all.getFirst());

        assertThat(readLong(result, "$.total")).isEqualTo(asked);
        List<Long> expected = new ArrayList<>(List.of(all.getFirst()));
        expected.addAll(all.subList(asked - PromptRepository.SAME_QUESTION_LIMIT + 1, asked));
        assertThat(ids(result)).containsExactlyElementsOf(expected);
        assertThat(ids(answers(all.getLast()))).containsExactlyElementsOf(
                LongStream.range(asked - PromptRepository.SAME_QUESTION_LIMIT, asked).mapToObj(i -> all.get((int) i))
                        .toList());
    }

    @Test
    void anUnknownChatIsNotFound() {
        assertThat(get("/api/prompts/{id}/answers", 999_999)).hasStatus(404);
    }

    @Test
    void theLookupUsesItsIndexInsteadOfReadingEveryQuestion() {
        long id = chat("alpha", QUESTION, "Seek back and poll again.", "gpt-5", "chatgpt", NOW);
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));

        String plan = tx.execute(status -> {
            jdbc.sql("set local enable_seqscan = off").update();
            return String.join("\n", jdbc.sql("explain " + PromptRepository.SAME_QUESTION).param("id", id)
                    .param("min", PromptRepository.SAME_QUESTION_MIN)
                    .param("limit", PromptRepository.SAME_QUESTION_LIMIT).query(String.class).list());
        });

        assertThat(plan).contains("idx_prompt_entry_question");
    }
}
