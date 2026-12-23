package com.kvn.promptstore.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.checklist.ChecklistService;
import com.kvn.promptstore.code.CodeService;
import com.kvn.promptstore.secret.SecretService;

/**
 * The background jobs read the chats a batch at a time that fits in memory, whatever the chats hold (PBACKUP-30
 * security review M2: 200 large rows at once ran the service out of memory on every start).
 */
class BackgroundBatchesApiTest extends ApiTestSupport {

    /** The size of each batch a job reads until nothing is left. */
    private static List<Integer> batches(IntUnaryOperator job) {
        List<Integer> sizes = new ArrayList<>();
        int n;
        while ((n = job.applyAsInt(200)) > 0) {
            sizes.add(n);
        }
        return sizes;
    }

    @Test
    void aBatchReadsAtMostSixteenMegabytesOfTextAndAlwaysOneChat() {
        for (int i = 0; i < 3; i++) {
            postJson("/api/prompts", Map.of("workspace", "w", "prompt", "big " + i, "response", "small"));
        }
        postJson("/api/prompts", Map.of("workspace", "w", "prompt", "small", "response", "small"));
        // three answers of 10 MB (as a restore can bring them), then every job reads every chat again (a newer version)
        jdbc.sql("update prompt_entry set response = repeat('x', 10000000) where prompt like 'big %'").update();
        jdbc.sql("update prompt_entry set code_version = 0, secret_version = 0, checklist_version = 0").update();

        // 10 MB, and 10 more would pass 16 MB: one at a time; the last one with the small chat after it
        assertThat(batches(getBean(CodeService.class)::indexPending)).as("code library").containsExactly(1, 1, 2);
        assertThat(batches(getBean(SecretService.class)::indexPending)).as("keys and passwords")
                .containsExactly(1, 1, 2);
        assertThat(batches(getBean(ChecklistService.class)::countPending)).as("checklists").containsExactly(1, 1, 2);
    }

    /** A made-up GitHub token: letters and digits mixed, as the check expects of a real one. */
    private static String token(int seed) {
        String pool = "aZ3kQ9mT7pX2vL5bN8cR4wY6hJ1sD0fG";
        StringBuilder b = new StringBuilder("ghp_");
        for (int i = 0; b.length() < 40; i++) {
            b.append(pool.charAt((i * 7 + seed) % pool.length()));
        }
        return b.toString();
    }

    /** What the jobs found in the chat: its code blocks, its checklist items and its keys. */
    private List<Object> found(long id) {
        return List.of(
                jdbc.sql("select code from code_block where prompt_id = ? order by position").param(id)
                        .query(String.class).list(),
                jdbc.sql("select checklist_items from prompt_entry where id = ?").param(id).query(Integer.class).single(),
                jdbc.sql("select count(*) from secret_finding where prompt_id = ?").param(id).query(Long.class).single());
    }

    @Test
    void ofEachTextTheJobsReadTheFirstEightMillionCharactersWhetherItIsSavedOrReadLater() {
        String answer = "```js\nfirst()\n```\n- [ ] first step\n" + token(3) + "\n" + "x".repeat(Batches.MAX_CHARS)
                + "\n```js\nlast()\n```\n- [ ] last step\n" + token(5) + "\n";
        long id = readLong(postJson("/api/prompts", Map.of("workspace", "w", "prompt", "long", "response", answer)),
                "$.id");
        List<Object> saved = found(id);
        assertThat(saved).as("as it is saved").containsExactly(List.of("first()"), 1, 1L);

        jdbc.sql("update prompt_entry set code_version = 0, secret_version = 0, checklist_version = 0").update();
        jdbc.sql("delete from code_block").update();
        jdbc.sql("delete from secret_finding").update();
        assertThat(batches(getBean(CodeService.class)::indexPending)).containsExactly(1);
        assertThat(batches(getBean(SecretService.class)::indexPending)).containsExactly(1);
        assertThat(batches(getBean(ChecklistService.class)::countPending)).containsExactly(1);
        assertThat(found(id)).as("read in the background").isEqualTo(saved);
    }

    @Test
    void smallChatsAreStillReadTwoHundredAtATime() {
        postJson("/api/prompts", Map.of("workspace", "w", "prompt", "first", "response", "r"));
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select w.id, 'chat ' || g, 'an answer', encode(sha256(('chat ' || g)::bytea), 'hex')
                from workspace w, generate_series(1, 250) g where w.name = 'w'""").update();
        jdbc.sql("update prompt_entry set code_version = 0, secret_version = 0, checklist_version = 0").update();
        assertThat(batches(getBean(CodeService.class)::indexPending)).containsExactly(200, 51);
        assertThat(batches(getBean(SecretService.class)::indexPending)).containsExactly(200, 51);
        assertThat(batches(getBean(ChecklistService.class)::countPending)).containsExactly(200, 51);
    }
}
