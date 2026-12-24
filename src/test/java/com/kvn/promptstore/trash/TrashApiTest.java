package com.kvn.promptstore.trash;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.prompt.PromptService;

/**
 * Recently deleted: a deleted chat waits 30 days before it is gone for good, so a slip can be undone. It comes back
 * exactly as it was (same id, times, star, tags, highlights, and the notes made from it point at it again); its code
 * blocks and keys-and-passwords findings are read again. Deleting forever, emptying the bin, and the clean-up after 30
 * days are the only ways a chat really goes.
 */
class TrashApiTest extends ApiTestSupport {

    private static final String QUESTION = "How do I retry a failed Kafka call?";
    private static final String ANSWER = "Use a retry with backoff:\n\n```java\nretry.withBackoff(5);\n```\n\nThen log it.";
    private static final String TOKEN = "ghp_" + made(36);

    private static String made(int length) {
        String pool = "aB3dE5fG7hJ9kLmN2pQ4rS6tU8vWxYz";
        StringBuilder b = new StringBuilder();
        for (int i = 0; b.length() < length; i++) {
            b.append(pool.charAt((i * 7 + 3) % pool.length()));
        }
        return b.toString();
    }

    private long chat(String workspace, String prompt, String response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "claude-opus-5-5");
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private void delete(long id) {
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);
    }

    private MvcTestResult bin(String... params) {
        var request = mvc.get().uri("/api/trash");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        MvcTestResult result = request.exchange();
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        List<Number> ids = list(result, path);
        return ids.stream().map(Number::longValue).toList();
    }

    private MvcTestResult restore(Object... ids) {
        MvcTestResult result = postJson("/api/trash/restore", Map.of("ids", new ArrayList<>(Arrays.asList(ids))));
        assertThat(result).hasStatusOk();
        return result;
    }

    private long inBin() {
        MvcTestResult summary = get("/api/trash/summary");
        assertThat(summary).hasStatusOk();
        return readLong(summary, "$.count");
    }

    private long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    @Test
    void aDeletedChatWaitsInRecentlyDeletedFor30Days() {
        long id = chat("alpha", QUESTION, ANSWER);
        delete(id);

        assertThat(get("/api/prompts/{id}", id)).hasStatus(404);
        assertThat(readLong(get("/api/workspaces"), "$[0].promptCount")).isZero();
        MvcTestResult bin = bin();
        assertThat(readLong(bin, "$.total")).isEqualTo(1);
        assertThat(readLong(bin, "$.keepDays")).isEqualTo(30);
        assertThat(readLong(bin, "$.items[0].id")).isEqualTo(id);
        assertThat((String) read(bin, "$.items[0].workspace")).isEqualTo("alpha");
        assertThat(readLong(bin, "$.items[0].workspaceId"))
                .isEqualTo(count("select id from workspace where name = 'alpha'"));
        assertThat((String) read(bin, "$.items[0].promptPreview")).isEqualTo(QUESTION);
        assertThat((String) read(bin, "$.items[0].responsePreview")).isEqualTo(ANSWER);
        assertThat((String) read(bin, "$.items[0].model")).isEqualTo("claude-opus-5-5");
        Instant deleted = Instant.parse(read(bin, "$.items[0].deletedAt"));
        assertThat(Duration.between(deleted, Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));
        assertThat(Instant.parse(read(bin, "$.items[0].keepUntil"))).isEqualTo(deleted.plus(Duration.ofDays(30)));
        assertThat(inBin()).isEqualTo(1);
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(404);
    }

    @Test
    void restoringGivesTheChatBackExactlyAsItWas() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", "alpha");
        body.put("prompt", QUESTION + "\nMy token: " + TOKEN);
        body.put("response", ANSWER);
        body.put("model", "claude-opus-5-5");
        body.put("source", "claude-code");
        body.put("conversationId", "conv-1");
        body.put("tags", List.of("kafka", "Mine"));
        long id = readLong(postJson("/api/prompts", body), "$.id");
        long next = readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "And then?", "response",
                "Log it.", "source", "claude-code", "conversationId", "conv-1")), "$.id");
        assertThat(mvc.put().uri("/api/prompts/{id}/star", id).exchange()).hasStatusOk();
        MvcTestResult highlight = postJson("/api/prompts/" + id + "/highlights", Map.of("field", "response",
                "quote", "retry with backoff", "prefix", "Use a ", "suffix", ":", "position", 6, "note", "the key idea"));
        assertThat(highlight).hasStatus(201);
        long note = readLong(postJson("/api/notes", Map.of("workspace", "alpha", "title", "Retry", "content",
                "Back off.", "sourcePromptId", id)), "$.id");
        String before = get("/api/prompts/{id}", id).getResponse().getContentAsString();
        String highlightsBefore = get("/api/prompts/{id}/highlights", id).getResponse().getContentAsString();
        long secrets = readLong(get("/api/secrets/summary"), "$.count");
        assertThat(secrets).isEqualTo(1);
        assertThat(count("select count(*) from code_block where prompt_id = ?", id)).isEqualTo(1);

        delete(id);
        assertThat(count("select count(*) from code_block where prompt_id = ?", id)).isZero();
        assertThat(count("select count(*) from highlight")).isZero();
        assertThat(readLong(get("/api/secrets/summary"), "$.count")).isZero();
        assertThat(value(get("/api/notes/{id}", note), "$.sourcePromptId")).isNull();
        MvcTestResult bin = bin();
        assertThat(value(bin, "$.items[0].starred")).isEqualTo(true);
        assertThat(readLong(bin, "$.items[0].highlightCount")).isEqualTo(1);
        assertThat((String) read(bin, "$.items[0].source")).isEqualTo("claude-code");

        MvcTestResult restored = restore(id);
        assertThat(readLong(restored, "$.restored[0].id")).isEqualTo(id);
        assertThat(readLong(restored, "$.restored[0].deletedId")).isEqualTo(id);
        assertThat((String) read(restored, "$.restored[0].workspace")).isEqualTo("alpha");
        assertThat(value(restored, "$.restored[0].merged")).isEqualTo(false);
        assertThat(ids(restored, "$.missing")).isEmpty();
        assertThat(get("/api/prompts/{id}", id).getResponse().getContentAsString()).isEqualTo(before);
        assertThat(get("/api/prompts/{id}/highlights", id).getResponse().getContentAsString()).isEqualTo(highlightsBefore);
        assertThat(readLong(get("/api/secrets/summary"), "$.count")).isEqualTo(secrets);
        assertThat(count("select count(*) from code_block where prompt_id = ?", id)).isEqualTo(1);
        assertThat(readLong(get("/api/notes/{id}", note), "$.sourcePromptId")).isEqualTo(id);
        assertThat(ids(get("/api/prompts/{id}/thread", next), "$.items[*].id")).contains(id, next);
        assertThat(inBin()).isZero();
        assertThat(readLong(get("/api/workspaces"), "$[0].promptCount")).isEqualTo(2);
    }

    @Test
    void everyColumnOfAChatIsKeptWhileItIsDeleted() {
        List<String> columns = jdbc.sql("""
                select column_name from information_schema.columns
                where table_name = 'prompt_entry' and is_generated = 'NEVER'
                  and column_name not in ('id', 'workspace_id', 'prompt', 'response')""").query(String.class).list();
        assertThat(new HashSet<>(TrashRepository.CHAT_COLUMNS)).isEqualTo(new HashSet<>(columns));
    }

    /** A chat already in Recently deleted when a column was added has nothing kept for it: it still comes back. */
    @Test
    void aChatDeletedBeforeSyncsColumnsWereKeptComesBack() {
        long a = chat("alpha", "one", "1");
        postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(a)));
        jdbc.sql("update deleted_chat set chat = chat - 'sync_id' - 'sync_made'").update();

        assertThat(ids(restore(a), "$.restored[*].id")).containsExactly(a);
    }

    @Test
    void deletingSeveralMovesThemAllAndOneRestoreBringsThemAllBack() {
        long a = chat("alpha", "one", "1");
        long b = chat("alpha", "two", "2");
        long c = chat("beta", "three", "3");
        chat("beta", "four", "4");

        MvcTestResult deleted = postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(a, b, c, 9999)));
        assertThat(readLong(deleted, "$.deleted")).isEqualTo(3);
        assertThat(ids(bin(), "$.items[*].id")).containsExactly(c, b, a);

        MvcTestResult restored = restore(a, b, c, a, null, 9999L);
        assertThat(ids(restored, "$.restored[*].id")).containsExactlyInAnyOrder(a, b, c);
        assertThat(ids(restored, "$.missing")).containsExactly(9999L);
        assertThat(count("select count(*) from prompt_entry")).isEqualTo(4);
        assertThat(inBin()).isZero();
    }

    @Test
    void deletingForeverAndEmptyingAreTheWaysOut() {
        long a = chat("alpha", "one", "1");
        long b = chat("alpha", "two", "2");
        long c = chat("alpha", "three", "3");
        postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(a, b, c)));

        assertThat(mvc.delete().uri("/api/trash/{id}", a).exchange()).hasStatus(204);
        MvcTestResult again = mvc.delete().uri("/api/trash/{id}", a).exchange();
        assertThat(again).hasStatus(404);
        assertThat((String) read(again, "$.detail")).contains("isn't in Recently deleted");
        MvcTestResult gone = restore(a);
        assertThat(ids(gone, "$.restored[*].id")).isEmpty();
        assertThat(ids(gone, "$.missing")).containsExactly(a);

        MvcTestResult emptied = mvc.delete().uri("/api/trash").exchange();
        assertThat(emptied).hasStatusOk();
        assertThat(readLong(emptied, "$.deleted")).isEqualTo(2);
        assertThat(inBin()).isZero();
        assertThat(count("select count(*) from prompt_entry")).isZero();
    }

    @Test
    void after30DaysADeletedChatIsGoneForGood() {
        long old = chat("alpha", "old", "1");
        long recent = chat("alpha", "recent", "2");
        delete(old);
        delete(recent);
        jdbc.sql("update deleted_chat set deleted_at = now() - interval '31 days' where id = ?").param(old).update();
        jdbc.sql("update deleted_chat set deleted_at = now() - interval '29 days' where id = ?").param(recent).update();

        assertThat(getBean(TrashService.class).purge()).isEqualTo(1);
        assertThat(ids(bin(), "$.items[*].id")).containsExactly(recent);
    }

    @Test
    void aChatComesBackEvenWhenItsWorkspaceWasDeletedMeanwhile() {
        long id = chat("Alpha project", QUESTION, ANSWER);
        long workspace = count("select id from workspace");
        delete(id);
        assertThat(mvc.delete().uri("/api/workspaces/{id}", workspace).exchange()).hasStatus(204);
        MvcTestResult bin = bin();
        assertThat(value(bin, "$.items[0].workspaceId")).isNull();
        assertThat((String) read(bin, "$.items[0].workspace")).isEqualTo("Alpha project");

        MvcTestResult restored = restore(id);
        assertThat(readLong(restored, "$.restored[0].id")).isEqualTo(id);
        assertThat((String) read(get("/api/prompts/{id}", id), "$.workspace")).isEqualTo("Alpha project");
        assertThat(readLong(restored, "$.restored[0].workspaceId")).isNotEqualTo(workspace);
    }

    @Test
    void whenTheSameChatWasSavedAgainTheTwoBecomeOne() {
        long id = chat("alpha", QUESTION, ANSWER);
        assertThat(mvc.put().uri("/api/prompts/{id}/star", id).exchange()).hasStatusOk();
        assertThat(postJson("/api/prompts/" + id + "/highlights", Map.of("field", "prompt", "quote", "Kafka",
                "position", 28, "note", "which one?"))).hasStatus(201);
        delete(id);
        long again = chat("alpha", QUESTION, ANSWER);
        assertThat(again).isNotEqualTo(id);

        MvcTestResult restored = restore(id);
        assertThat(readLong(restored, "$.restored[0].id")).isEqualTo(again);
        assertThat(readLong(restored, "$.restored[0].deletedId")).isEqualTo(id);
        assertThat(value(restored, "$.restored[0].merged")).isEqualTo(true);
        assertThat(value(get("/api/prompts/{id}", again), "$.starredAt")).isNotNull();
        assertThat((String) read(get("/api/prompts/{id}/highlights", again), "$[0].note")).isEqualTo("which one?");
        assertThat(get("/api/prompts/{id}", id)).hasStatus(404);
        assertThat(inBin()).isZero();
        restore(); // nothing asked, nothing done
    }

    @Test
    void theBinFindsChatsByTheirWordsInAnyCase() {
        long kafka = chat("alpha", "How to RETRY a Kafka call?", "Use backoff.");
        long sure = chat("alpha", "Are you 100% sure?", "Yes.");
        long deploy = chat("beta", "Deploy it", "Run kubectl apply, then retry the rollout.");
        postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(kafka, sure, deploy)));

        assertThat(ids(bin("q", "retry"), "$.items[*].id")).containsExactly(deploy, kafka);
        assertThat(ids(bin("q", "retry kafka"), "$.items[*].id")).containsExactly(kafka);
        assertThat(ids(bin("q", "\"retry the\""), "$.items[*].id")).containsExactly(deploy);
        assertThat(ids(bin("q", "100%"), "$.items[*].id")).containsExactly(sure);
        assertThat(ids(bin("q", "0_"), "$.items[*].id")).isEmpty();
        MvcTestResult second = bin("q", "retry", "size", "1", "page", "1");
        assertThat(readLong(second, "$.total")).isEqualTo(2);
        assertThat(ids(second, "$.items[*].id")).containsExactly(kafka);
        MvcTestResult tooLong = mvc.get().uri("/api/trash").param("q", "a".repeat(2001)).exchange();
        assertThat(tooLong).hasStatus(400);
    }

    @Test
    void theBinGivesTheIdsOfEveryChatItFindsSoTheyCanAllComeBackAtOnce() {
        List<Long> kafka = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            kafka.add(chat("alpha", "Kafka question " + i, "Answer " + i));
        }
        long spring = chat("beta", "Spring question", "Answer");
        postJson("/api/prompts/bulk-delete", Map.of("ids", kafka));
        delete(spring); // deleted last, so it comes first

        MvcTestResult all = get("/api/trash/ids");
        assertThat(all).hasStatusOk();
        assertThat(readLong(all, "$.total")).isEqualTo(26);
        assertThat(ids(all, "$.ids")).isEqualTo(ids(bin("size", "100"), "$.items[*].id")).hasSize(26)
                .startsWith(spring);

        MvcTestResult found = mvc.get().uri("/api/trash/ids").param("q", "KAFKA").exchange();
        assertThat(found).hasStatusOk();
        assertThat(ids(found, "$.ids")).isEqualTo(ids(bin("q", "kafka", "size", "100"), "$.items[*].id"))
                .containsExactlyInAnyOrderElementsOf(kafka);

        MvcTestResult first = mvc.get().uri("/api/trash/ids").param("q", "kafka").param("limit", "5").exchange();
        assertThat(readLong(first, "$.total")).isEqualTo(25);
        assertThat(ids(first, "$.ids")).isEqualTo(ids(found, "$.ids").subList(0, 5));
        MvcTestResult unlimited = mvc.get().uri("/api/trash/ids").param("limit", "0").exchange();
        assertThat(ids(unlimited, "$.ids")).hasSize(26);

        restore(ids(found, "$.ids").toArray());
        assertThat(ids(get("/api/trash/ids"), "$.ids")).containsExactly(spring);
        assertThat(mvc.get().uri("/api/trash/ids").param("q", "a".repeat(2001)).exchange()).hasStatus(400);
    }

    @Test
    void imagesOfARecentlyDeletedChatAreKeptUntilItIsGoneForGood() {
        String sha = "ab".repeat(32);
        jdbc.sql("insert into attachment (sha256, content_type, filename, size_bytes, data, created_at) "
                + "values (?, 'image/png', 'chart.png', 1, '\\x00'::bytea, now() - interval '2 days')").param(sha).update();
        long id = chat("alpha", "A chart?", "![chart](/api/attachments/" + sha + "/chart.png)");
        delete(id);

        assertThat(getBean(AttachmentService.class).deleteUnreferenced()).isZero();
        assertThat(mvc.delete().uri("/api/trash/{id}", id).exchange()).hasStatus(204);
        assertThat(getBean(AttachmentService.class).deleteUnreferenced()).isEqualTo(1);
    }

    @Test
    void restoringVeryManyChatsLeavesTheirCodeAndKeysToTheBackgroundJobs() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i <= TrashService.READ_AT_ONCE; i++) {
            items.add(Map.of("workspace", "alpha", "prompt", "question " + i, "response",
                    "```sh\necho " + i + "\n```\ntoken " + TOKEN));
        }
        List<Long> chats = ids(postJson("/api/prompts/bulk", Map.of("items", items)), "$.results[*].id");
        postJson("/api/prompts/bulk-delete", Map.of("ids", chats));

        MvcTestResult restored = restore(chats.toArray());
        assertThat(ids(restored, "$.restored[*].id")).hasSize(TrashService.READ_AT_ONCE + 1);
        assertThat(count("select count(*) from prompt_entry where code_version = 0 and secret_version = 0"))
                .isEqualTo(TrashService.READ_AT_ONCE + 1);
        assertThat(count("select count(*) from code_block")).isZero();
        getBean(com.kvn.promptstore.code.CodeService.class).indexPending(500);
        getBean(com.kvn.promptstore.secret.SecretService.class).indexPending(500);
        assertThat(count("select count(*) from code_block")).isEqualTo(TrashService.READ_AT_ONCE + 1);
        assertThat(count("select count(*) from secret_finding")).isEqualTo(TrashService.READ_AT_ONCE + 1);
    }

    @Test
    void twoDeletesOfTheSameChatsAtOnceKeepOneCopyOfEach() throws Exception {
        List<Long> chats = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            chats.add(chat("alpha", "question " + i, "answer " + i));
        }
        PromptService service = getBean(PromptService.class);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            runs.add(pool.submit(() -> {
                start.await();
                return service.bulkDelete(chats);
            }));
        }
        start.countDown();
        int deleted = 0;
        for (Future<Integer> run : runs) {
            deleted += run.get();
        }
        pool.shutdown();
        assertThat(deleted).isEqualTo(5);
        assertThat(inBin()).isEqualTo(5);
    }
}
