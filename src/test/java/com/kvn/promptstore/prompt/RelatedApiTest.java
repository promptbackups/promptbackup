package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/** Related answers: earlier answers to similar questions, found on this PC from the words the questions share. */
class RelatedApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response)),
                "$.id");
    }

    private MvcTestResult related(long id, String query) {
        return get("/api/prompts/{id}/related" + query, id);
    }

    @Test
    void relatedAnswersShareSeveralDistinctiveWordsOfTheQuestionMostSharedFirst() {
        long source = backup("alpha", "How do I retry a Kafka consumer without blocking the partition?", "Use a retry topic.");
        long closest = backup("alpha", "Kafka consumer retry with exponential backoff", "Use @RetryableTopic.");
        long partition = backup("beta", "Kafka partition rebalancing explained", "Consumers share partitions.");
        backup("alpha", "Write a PowerShell one-liner to find the biggest files", "Get-ChildItem ...");
        backup("alpha", "Spring retry annotation", "Use @Retryable."); // one shared word is not enough
        mvc.put().uri("/api/prompts/{id}/star", partition).exchange();

        var found = related(source, "");
        assertThat(found).hasStatusOk();
        assertThat((List<Integer>) read(found, "$[*].id")).containsExactly((int) closest, (int) partition);
        assertThat((String) read(found, "$[1].workspace")).isEqualTo("beta");
        assertThat((String) read(found, "$[1].starredAt")).isNotBlank();
        assertThat((String) read(found, "$[0].promptPreview")).startsWith("Kafka consumer retry");
    }

    @Test
    void theLimitKeepsTheBestOnes() {
        long source = backup("alpha", "How do I retry a Kafka consumer without blocking the partition?", "r");
        long closest = backup("alpha", "Kafka consumer retry with exponential backoff", "r");
        backup("alpha", "Kafka partition rebalancing explained", "r");

        assertThat((List<Integer>) read(related(source, "?limit=1"), "$[*].id")).containsExactly((int) closest);
    }

    @Test
    void aQuestionWithNothingDistinctiveHasNoRelatedAnswers() {
        long source = backup("alpha", "ok", "Done.");
        backup("alpha", "ok then", "Fine.");
        backup("alpha", "Kafka consumer retry with exponential backoff", "r");

        assertThat((List<Object>) read(related(source, ""), "$")).isEmpty();
    }

    @Test
    void oddCharactersInTheQuestionNeverBreakTheLookup() {
        long source = backup("alpha", "Why does C:\\Users\\me\\app 'fail' with a:b & c | !d (e) <f> \"quoted\" \\\\server path?",
                "r");
        backup("alpha", "The C:\\Users\\me\\app path fails with quoted server names", "r");

        var found = related(source, "");
        assertThat(found).hasStatusOk();
    }

    @Test
    void anAnswerThatDoesNotExistHasNoRelatedAnswers() {
        assertThat(related(999, "")).hasStatus(404);
    }
}
