package com.kvn.promptstore.savedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Saved searches ("smart folders"): a search with all its filters, kept under a name in the sidebar, so a search that
 * took several clicks to build is one click away. They go away with their workspace or notebook and travel with
 * backups.
 */
class SavedSearchApiTest extends ApiTestSupport {

    private long workspace(String name) {
        return readLong(postJson("/api/workspaces", Map.of("name", name)), "$.id");
    }

    private long notebook(long workspaceId, String name) {
        return readLong(postJson("/api/notebooks", Map.of("workspaceId", workspaceId, "name", name)), "$.id");
    }

    private MvcTestResult save(Map<String, ?> body) {
        return postJson("/api/saved-searches", body);
    }

    private long saveId(Map<String, ?> body) {
        MvcTestResult saved = save(body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private void refused(Map<String, ?> body, int status, String reason) {
        MvcTestResult result = save(body);
        assertThat(result).hasStatus(status);
        assertThat((String) read(result, "$.detail")).contains(reason);
    }

    private List<String> names() {
        return read(get("/api/saved-searches"), "$[*].name");
    }

    private MvcTestResult importGzip(byte[] body) {
        return mvc.post().uri("/api/backup/import").contentType("application/gzip").content(body).exchange();
    }

    @Test
    void aSearchIsSavedWithEveryFilter() {
        long alpha = workspace("alpha");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Kafka retries");
        body.put("view", "prompts");
        body.put("workspaceId", alpha);
        body.put("q", "kafka retry -spring ");
        body.put("mode", "fuzzy");
        body.put("scope", "response");
        body.put("sort", "newest");
        body.put("model", "gpt-5.1");
        body.put("source", " copilot-mcp ");
        body.put("tags", List.of("Kafka", "retry", "kafka"));
        body.put("from", "2026-11-01");
        body.put("to", "2026-11-30");
        body.put("starred", true);
        body.put("contains", List.of("image", "Code", "code"));

        MvcTestResult saved = save(body);

        assertThat(saved).hasStatus(201);
        assertThat(readLong(saved, "$.id")).isPositive();
        assertThat((String) read(saved, "$.name")).isEqualTo("Kafka retries");
        assertThat((String) read(saved, "$.view")).isEqualTo("prompts");
        assertThat(readLong(saved, "$.workspaceId")).isEqualTo(alpha);
        assertThat((String) read(saved, "$.workspace")).isEqualTo("alpha");
        assertThat(value(saved, "$.notebookId")).isNull();
        assertThat((String) read(saved, "$.q")).isEqualTo("kafka retry -spring "); // verbatim, like the search box
        assertThat((String) read(saved, "$.mode")).isEqualTo("fuzzy");
        assertThat((String) read(saved, "$.scope")).isEqualTo("response");
        assertThat((String) read(saved, "$.sort")).isEqualTo("newest");
        assertThat((String) read(saved, "$.model")).isEqualTo("gpt-5.1");
        assertThat((String) read(saved, "$.source")).isEqualTo("copilot-mcp"); // the AI tool, as the filter names it
        assertThat(list(saved, "$.tags")).containsExactly("kafka", "retry");
        assertThat((String) read(saved, "$.from")).isEqualTo("2026-11-01");
        assertThat((String) read(saved, "$.to")).isEqualTo("2026-11-30");
        assertThat((Boolean) read(saved, "$.starred")).isTrue();
        assertThat(list(saved, "$.contains")).containsExactly("code", "image"); // one of each, in the filters' order
        assertThat((String) read(saved, "$.createdAt")).isNotBlank();
        assertThat(names()).containsExactly("Kafka retries");
    }

    @Test
    void whatTheRequestLeavesOutGetsTheSearchDefaults() {
        MvcTestResult saved = save(Map.of("name", "docker", "q", "docker compose"));

        assertThat(saved).hasStatus(201);
        assertThat((String) read(saved, "$.view")).isEqualTo("prompts");
        assertThat(value(saved, "$.workspaceId")).isNull();
        assertThat(value(saved, "$.workspace")).isNull();
        assertThat((String) read(saved, "$.mode")).isEqualTo("fulltext");
        assertThat((String) read(saved, "$.scope")).isEqualTo("all");
        assertThat((String) read(saved, "$.sort")).isEqualTo("auto");
        assertThat(value(saved, "$.model")).isNull();
        assertThat(value(saved, "$.source")).isNull();
        assertThat(list(saved, "$.tags")).isEmpty();
        assertThat(value(saved, "$.from")).isNull();
        assertThat(value(saved, "$.to")).isNull();
        assertThat((Boolean) read(saved, "$.starred")).isFalse();
        assertThat(list(saved, "$.contains")).isEmpty();
    }

    @Test
    void theListIsSortedByNameIgnoringCase() {
        saveId(Map.of("name", "kafka", "q", "kafka"));
        saveId(Map.of("name", "Docker", "q", "docker"));
        saveId(Map.of("name", "argo", "q", "argo"));

        assertThat(names()).containsExactly("argo", "Docker", "kafka");
    }

    @Test
    void namesAreTrimmedRequiredAndUniqueIgnoringCase() {
        assertThat((String) read(save(Map.of("name", "  Kafka retries  ", "q", "kafka")), "$.name"))
                .isEqualTo("Kafka retries");

        refused(Map.of("name", "kafka RETRIES", "q", "other"), 409, "Kafka retries");
        refused(Map.of("name", "   ", "q", "x"), 400, "name");
        refused(Map.of("q", "x"), 400, "name");
        refused(Map.of("name", "n".repeat(256), "q", "x"), 400, "255");
        assertThat(names()).containsExactly("Kafka retries");
    }

    @Test
    void filtersThatCannotRunAreRefusedWithTheReason() {
        refused(Map.of("name", "a", "mode", "psychic"), 400, "search mode");
        refused(Map.of("name", "a", "scope", "title"), 400, "title");
        refused(Map.of("name", "a", "sort", "random"), 400, "random");
        refused(Map.of("name", "a", "view", "photos"), 400, "photos");
        refused(Map.of("name", "a", "from", "2026-13-01"), 400, "2026-13-01");
        refused(Map.of("name", "a", "from", "2026-11-30", "to", "2026-11-01"), 400, "after");
        refused(Map.of("name", "a", "q", "x".repeat(2_001)), 400, "too long");
        refused(Map.of("name", "a", "workspaceId", 999), 404, "#999");
        refused(Map.of("name", "a", "contains", List.of("code", "pdf")), 400, "pdf");
        refused(Map.of("name", "a", "source", "s".repeat(65)), 400, "64"); // no saved chat has a longer tool name
        assertThat(names()).isEmpty();
    }

    @Test
    void aNotesSearchKeepsItsNotebookAndLeavesOutWhatOnlyAnswersHave() {
        long alpha = workspace("alpha");
        long kafka = notebook(alpha, "Kafka");

        MvcTestResult saved = save(Map.of("name", "retry notes", "view", "notes", "notebookId", kafka, "q", "retry",
                "scope", "response", "model", "gpt-5.1", "starred", true, "sort", "newest", "contains", List.of("code"),
                "source", "copilot-mcp"));

        assertThat(saved).hasStatus(201);
        assertThat((String) read(saved, "$.view")).isEqualTo("notes");
        assertThat(readLong(saved, "$.workspaceId")).isEqualTo(alpha); // the notebook's workspace
        assertThat(readLong(saved, "$.notebookId")).isEqualTo(kafka);
        assertThat((String) read(saved, "$.notebook")).isEqualTo("Kafka");
        assertThat((String) read(saved, "$.sort")).isEqualTo("newest");
        assertThat((String) read(saved, "$.scope")).isEqualTo("all");
        assertThat(value(saved, "$.model")).isNull();
        assertThat((Boolean) read(saved, "$.starred")).isFalse();
        assertThat(list(saved, "$.contains")).isEmpty(); // notes hold no code blocks of their own to filter by
        assertThat(value(saved, "$.source")).isNull(); // nor are they filtered by AI tool

        // a search of answers has no notebook
        assertThat(value(save(Map.of("name", "answers", "notebookId", kafka)), "$.notebookId")).isNull();
        // a notebook belongs to one workspace
        long beta = workspace("beta");
        refused(Map.of("name", "x", "view", "notes", "workspaceId", beta, "notebookId", kafka), 400, "beta");
        refused(Map.of("name", "y", "view", "notes", "notebookId", 999), 404, "#999");
    }

    @Test
    void renamingKeepsTheSearchAndTheNameUnique() {
        long id = saveId(Map.of("name", "kafka", "q", "kafka retry", "starred", true));
        saveId(Map.of("name", "docker", "q", "docker"));

        MvcTestResult renamed = putJson("/api/saved-searches/" + id, Map.of("name", " Kafka (starred) "));

        assertThat(renamed).hasStatusOk();
        assertThat((String) read(renamed, "$.name")).isEqualTo("Kafka (starred)");
        assertThat((String) read(renamed, "$.q")).isEqualTo("kafka retry");
        assertThat((Boolean) read(renamed, "$.starred")).isTrue();
        assertThat(putJson("/api/saved-searches/" + id, Map.of("name", "KAFKA (STARRED)"))).hasStatusOk();
        assertThat(putJson("/api/saved-searches/" + id, Map.of("name", "Docker"))).hasStatus(409);
        assertThat(putJson("/api/saved-searches/" + id, Map.of("name", ""))).hasStatus(400);
        assertThat(putJson("/api/saved-searches/999", Map.of("name", "x"))).hasStatus(404);
        assertThat(names()).containsExactly("docker", "KAFKA (STARRED)");
    }

    @Test
    void deletingASavedSearchLeavesEveryAnswerWhereItIs() {
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "kafka retry", "response", "Use a DLT."));
        long id = saveId(Map.of("name", "kafka", "q", "kafka"));

        assertThat(mvc.delete().uri("/api/saved-searches/{id}", id).exchange()).hasStatus(204);

        assertThat(names()).isEmpty();
        assertThat(readLong(get("/api/prompts/search?q=kafka"), "$.total")).isEqualTo(1);
        assertThat(mvc.delete().uri("/api/saved-searches/{id}", id).exchange()).hasStatus(404);
    }

    @Test
    void aSavedSearchGoesAwayWithItsWorkspaceOrNotebook() {
        long alpha = workspace("alpha");
        long beta = workspace("beta");
        long kafka = notebook(beta, "Kafka");
        saveId(Map.of("name", "everywhere", "q", "kafka"));
        saveId(Map.of("name", "in alpha", "workspaceId", alpha, "q", "kafka"));
        saveId(Map.of("name", "in beta", "workspaceId", beta, "q", "kafka"));
        saveId(Map.of("name", "kafka notebook", "view", "notes", "notebookId", kafka));

        assertThat(mvc.delete().uri("/api/workspaces/{id}", alpha).exchange()).hasStatus(204);
        assertThat(mvc.delete().uri("/api/notebooks/{id}", kafka).exchange()).hasStatus(204);

        assertThat(names()).containsExactly("everywhere", "in beta");
    }

    @Test
    void atMost200SavedSearches() {
        jdbc.sql("insert into saved_search(name) select 'search ' || n from generate_series(1, 200) n").update();

        refused(Map.of("name", "one more", "q", "x"), 400, "200");
    }

    @Test
    void savedSearchesTravelWithBackups() {
        long alpha = workspace("alpha");
        long kafka = notebook(alpha, "Kafka");
        saveId(Map.of("name", "everywhere", "q", "kafka", "tags", List.of("retry"), "from", "2026-11-01"));
        saveId(Map.of("name", "alpha starred", "workspaceId", alpha, "starred", true, "sort", "newest", "contains",
                List.of("highlight", "code"), "source", "claude-code-mcp"));
        saveId(Map.of("name", "kafka notes", "view", "notes", "notebookId", kafka, "q", "dlt"));
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        // into another database, where the workspace gets another id
        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
        workspace("zeta");
        MvcTestResult restored = importGzip(export);

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.savedSearchesImported")).isEqualTo(3);
        assertThat(readLong(restored, "$.savedSearchesSkipped")).isZero();
        MvcTestResult list = get("/api/saved-searches");
        assertThat(list(list, "$[*].name")).containsExactly("alpha starred", "everywhere", "kafka notes");
        assertThat((String) read(list, "$[0].workspace")).isEqualTo("alpha");
        assertThat((Boolean) read(list, "$[0].starred")).isTrue();
        assertThat((String) read(list, "$[0].sort")).isEqualTo("newest");
        assertThat(list(list, "$[0].contains")).containsExactly("code", "highlight");
        assertThat((String) read(list, "$[0].source")).isEqualTo("claude-code-mcp");
        assertThat(list(list, "$[1].contains")).isEmpty();
        assertThat(value(list, "$[1].source")).isNull();
        assertThat(value(list, "$[1].workspaceId")).isNull();
        assertThat(list(list, "$[1].tags")).containsExactly("retry");
        assertThat((String) read(list, "$[1].from")).isEqualTo("2026-11-01");
        assertThat((String) read(list, "$[2].view")).isEqualTo("notes");
        assertThat((String) read(list, "$[2].workspace")).isEqualTo("alpha");
        assertThat((String) read(list, "$[2].notebook")).isEqualTo("Kafka");

        // restoring the same file again adds nothing: the names are taken
        MvcTestResult again = importGzip(export);
        assertThat(readLong(again, "$.savedSearchesImported")).isZero();
        assertThat(readLong(again, "$.savedSearchesSkipped")).isEqualTo(3);
        assertThat(names()).hasSize(3);
    }
}
