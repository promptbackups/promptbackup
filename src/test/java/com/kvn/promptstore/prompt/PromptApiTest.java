package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

class PromptApiTest extends ApiTestSupport {

    private MvcTestResult backup(String workspace, String prompt, String response, List<String> tags) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "gpt-5.1");
        body.put("source", "copilot-mcp");
        body.put("tags", tags);
        return postJson("/api/prompts", body);
    }

    @Test
    void backupCreatesThenDetectsDuplicate() {
        var first = backup("alpha", "How do I retry kafka?", "Use a DLT.", List.of("kafka"));
        assertThat(first).hasStatus(201);
        assertThat((Boolean) read(first, "$.duplicate")).isFalse();
        assertThat((String) read(first, "$.workspace")).isEqualTo("alpha");

        var second = backup("ALPHA", "How do I retry kafka?", "Use a DLT.", List.of("kafka"));
        assertThat(second).hasStatus(200);
        assertThat((Boolean) read(second, "$.duplicate")).isTrue();
        assertThat(readLong(second, "$.id")).isEqualTo(readLong(first, "$.id"));
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void roundTripsUnicodeAndCrlfExactly() {
        String prompt = "naïve 🚀\r\n\tcode\r\n";
        String response = "  leading and trailing spaces  \r\n```java\r\nint x = 1;\r\n```\r\n";
        long id = readLong(backup("alpha", prompt, response, List.of()), "$.id");

        var got = get("/api/prompts/{id}", id);
        assertThat(got).hasStatusOk();
        assertThat((String) read(got, "$.prompt")).isEqualTo(prompt);
        assertThat((String) read(got, "$.response")).isEqualTo(response);
        assertThat((String) read(got, "$.model")).isEqualTo("gpt-5.1");
        assertThat((String) read(got, "$.source")).isEqualTo("copilot-mcp");
    }

    @Test
    void tagsAreNormalised() {
        long id = readLong(backup("alpha", "p", "r", List.of("Kafka", " retry ", "kafka", "  ")), "$.id");
        assertThat((List<String>) read(get("/api/prompts/{id}", id), "$.tags")).containsExactly("kafka", "retry");
    }

    @Test
    void updateChangesTextTagsAndWorkspace() {
        long id = readLong(backup("alpha", "old prompt", "old response", List.of("a")), "$.id");
        long betaId = readLong(postJson("/api/workspaces", Map.of("name", "beta")), "$.id");

        var updated = putJson("/api/prompts/" + id, Map.of(
                "workspaceId", betaId, "prompt", "new prompt", "response", "new response",
                "model", "claude-opus-5-5", "tags", List.of("b", "c")));
        assertThat(updated).hasStatusOk();

        var got = get("/api/prompts/{id}", id);
        assertThat((String) read(got, "$.prompt")).isEqualTo("new prompt");
        assertThat((String) read(got, "$.response")).isEqualTo("new response");
        assertThat((String) read(got, "$.model")).isEqualTo("claude-opus-5-5");
        assertThat((String) read(got, "$.workspace")).isEqualTo("beta");
        assertThat((List<String>) read(got, "$.tags")).containsExactly("b", "c");
        assertThat((String) read(got, "$.source")).isEqualTo("copilot-mcp");
    }

    @Test
    void updateIntoExistingDuplicateReturns409() {
        backup("alpha", "same", "same", List.of());
        long id = readLong(backup("alpha", "other", "other", List.of()), "$.id");
        var conflict = putJson("/api/prompts/" + id, Map.of("prompt", "same", "response", "same"));
        assertThat(conflict).hasStatus(409);
    }

    @Test
    void deleteReturns204Then404() {
        long id = readLong(backup("alpha", "p", "r", List.of()), "$.id");
        assertThat(mvc.delete().uri("/api/prompts/" + id).exchange()).hasStatus(204);
        assertThat(get("/api/prompts/{id}", id)).hasStatus(404);
        assertThat(mvc.delete().uri("/api/prompts/" + id).exchange()).hasStatus(404);
    }

    @Test
    void bulkDeleteIgnoresUnknownIds() {
        long a = readLong(backup("alpha", "p1", "r", List.of()), "$.id");
        readLong(backup("alpha", "p2", "r", List.of()), "$.id");

        var result = postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(a, 9999)));
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.deleted")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void missingPromptReturns400() {
        assertThat(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "   "))).hasStatus(400);
    }

    @Test
    void missingWorkspaceUsesDefault() {
        var created = postJson("/api/prompts", Map.of("prompt", "hello"));
        assertThat(created).hasStatus(201);
        assertThat((String) read(created, "$.workspace")).isEqualTo("default");
    }

    @Test
    void responseDefaultsToEmptyAndSourceToManual() {
        long id = readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "only a prompt")), "$.id");
        var got = get("/api/prompts/{id}", id);
        assertThat((String) read(got, "$.response")).isEmpty();
        assertThat((String) read(got, "$.source")).isEqualTo("manual");
    }

    @Test
    void backupMessages() {
        var first = backup("alpha", "p", "r", List.of());
        assertThat((String) read(first, "$.message")).isEqualTo("Backed up");
        var again = backup("alpha", "p", "r", List.of());
        assertThat((String) read(again, "$.message")).isEqualTo("Already backed up");
    }

    @Test
    void capturedAtOverridesCreatedAt() {
        long id = readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "old one",
                "capturedAt", "2025-01-02T03:04:05Z")), "$.id");
        assertThat((String) read(get("/api/prompts/{id}", id), "$.createdAt")).startsWith("2025-01-02T03:04:05");
    }

    @Test
    void metadataTruncatedWithEllipsis() {
        long id = readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "p",
                "model", "m".repeat(200), "source", "s".repeat(100), "conversationId", "c".repeat(300))), "$.id");
        var got = get("/api/prompts/{id}", id);
        assertThat((String) read(got, "$.model")).hasSize(128).endsWith("…");
        assertThat((String) read(got, "$.source")).hasSize(64).endsWith("…");
        assertThat((String) read(got, "$.conversationId")).hasSize(255).endsWith("…");
    }

    @Test
    void bulkImportIsAtomicAndCounts() {
        var result = postJson("/api/prompts/bulk", Map.of("items", List.of(
                Map.of("workspace", "alpha", "prompt", "a", "response", "1"),
                Map.of("workspace", "beta", "prompt", "b", "response", "2"),
                Map.of("workspace", "alpha", "prompt", "a", "response", "1"))));
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.received")).isEqualTo(3);
        assertThat(readLong(result, "$.created")).isEqualTo(2);
        assertThat(readLong(result, "$.duplicates")).isEqualTo(1);
        assertThat((List<Boolean>) read(result, "$.results[*].duplicate")).containsExactly(false, false, true);
    }

    @Test
    void bulkImportReportsItemIndexAndInsertsNothing() {
        var result = postJson("/api/prompts/bulk", Map.of("items", List.of(
                Map.of("workspace", "alpha", "prompt", "fine"),
                Map.of("workspace", "alpha", "prompt", "  "))));
        assertThat(result).hasStatus(400);
        assertThat((String) read(result, "$.detail")).contains("items[1]");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
    }

    @Test
    void listPromptsReturnsPageDto() {
        long a = readLong(backup("alpha", "p1", "r", List.of()), "$.id");
        long b = readLong(backup("alpha", "p2", "r", List.of()), "$.id");
        long c = readLong(backup("beta", "p3", "r", List.of()), "$.id");
        jdbc.sql("update prompt_entry set created_at = now() - make_interval(mins => ?) where id = ?").params(3, a).update();
        jdbc.sql("update prompt_entry set created_at = now() - make_interval(mins => ?) where id = ?").params(2, b).update();

        var page = get("/api/prompts?size=2");
        assertThat(page).hasStatusOk();
        assertThat(((List<Number>) read(page, "$.content[*].id")).stream().map(Number::longValue)).containsExactly(c, b);
        assertThat(readLong(page, "$.totalElements")).isEqualTo(3);
        assertThat(readLong(page, "$.totalPages")).isEqualTo(2);
        assertThat(readLong(page, "$.number")).isZero();
        assertThat(readLong(page, "$.size")).isEqualTo(2);
        long alpha = jdbc.sql("select id from workspace where name = 'alpha'").query(Long.class).single();
        assertThat(readLong(get("/api/prompts?workspaceId={id}", alpha), "$.totalElements")).isEqualTo(2);
    }

    @Test
    void bulkDeleteIgnoresNullsAndDuplicates() {
        long a = readLong(backup("alpha", "p1", "r", List.of()), "$.id");
        var ids = new java.util.ArrayList<Long>(java.util.Arrays.asList(a, a, null, 999L));
        var result = postJson("/api/prompts/bulk-delete", Map.of("ids", ids));
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.deleted")).isEqualTo(1);
    }

    @Test
    void concurrentIdenticalBackupsConvergeOnOneRow() throws Exception {
        var service = getBean(PromptService.class);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var start = new java.util.concurrent.CountDownLatch(1);
        var futures = new java.util.ArrayList<java.util.concurrent.Future<BackupResult>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return service.backup(new PromptInput("Race-WS", null, "same prompt", "same response", null, null,
                        List.of(), null, null, null));
            }));
        }
        start.countDown();
        var ids = new java.util.HashSet<Long>();
        for (var f : futures) {
            ids.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS).id());
        }
        pool.shutdown();
        assertThat(ids).hasSize(1);
        assertThat(jdbc.sql("select count(*) from workspace where lower(name) = 'race-ws'").query(Long.class).single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void facetsCountTagsPerWorkspace() {
        backup("alpha", "p1", "r", List.of("a", "b"));
        backup("alpha", "p2", "r", List.of("b"));
        backup("beta", "p3", "r", List.of("c"));
        long alphaId = jdbc.sql("select id from workspace where name = 'alpha'").query(Long.class).single();

        var facets = get("/api/prompts/facets?workspaceId={id}", alphaId);
        assertThat(facets).hasStatusOk();
        assertThat((List<String>) read(facets, "$.tags[*].tag")).containsExactly("b", "a");
        assertThat((List<Integer>) read(facets, "$.tags[*].count")).containsExactly(2, 1);
        assertThat((List<String>) read(facets, "$.models")).containsExactly("gpt-5.1");

        var all = get("/api/prompts/facets");
        assertThat((List<String>) read(all, "$.tags[*].tag")).containsExactly("b", "a", "c");
    }
}
