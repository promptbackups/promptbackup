package com.kvn.promptstore.note;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.ApiTestSupport;

class NoteApiTest extends ApiTestSupport {

    private long create(String workspace, String title, String content, List<String> tags) {
        var created = postJson("/api/notes", Map.of("workspace", workspace, "title", title, "content", content, "tags", tags));
        assertThat(created).hasStatus(201);
        return readLong(created, "$.id");
    }

    private long prompt(String workspace, String prompt, String response, List<String> tags) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "model", "gpt-5.1", "tags", tags)), "$.id");
    }

    private List<Long> ids(String... params) {
        var request = mvc.get().uri("/api/notes/search");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        var result = request.exchange();
        assertThat(result).hasStatusOk();
        return ((List<Number>) read(result, "$.items[*].id")).stream().map(Number::longValue).toList();
    }

    @Test
    void createAndGetNote() {
        String content = "The P&I project code is at `/Users/someone/projects`.\r\n";
        long id = create("PandIProject", "Code location", content, List.of("Project-Path"));

        var got = get("/api/notes/{id}", id);
        assertThat(got).hasStatusOk();
        assertThat((String) read(got, "$.title")).isEqualTo("Code location");
        assertThat((String) read(got, "$.content")).isEqualTo(content);
        assertThat((String) read(got, "$.workspace")).isEqualTo("PandIProject");
        assertThat((String) read(got, "$.notebook")).isEqualTo("General");
        assertThat((List<String>) read(got, "$.tags")).containsExactly("project-path");
        assertThat((String) read(got, "$.source")).isEqualTo("manual");
    }

    @Test
    void noteDefaultsToGeneralNotebookAndDefaultWorkspace() {
        var created = postJson("/api/notes", Map.of("title", "loose", "content", "x"));
        assertThat(created).hasStatus(201);
        assertThat((String) read(created, "$.workspace")).isEqualTo("default");
        assertThat((String) read(created, "$.notebook")).isEqualTo("General");
    }

    @Test
    void noteViaNotebookIdUsesItsWorkspace() {
        long nb = readLong(postJson("/api/notebooks", Map.of("workspace", "alpha", "name", "Design")), "$.id");
        var created = postJson("/api/notes", Map.of("notebookId", nb, "workspace", "ignored", "title", "t", "content", "c"));
        assertThat((String) read(created, "$.workspace")).isEqualTo("alpha");
        assertThat((String) read(created, "$.notebook")).isEqualTo("Design");
        assertThat(jdbc.sql("select count(*) from workspace where name = 'ignored'").query(Long.class).single()).isZero();
    }

    @Test
    void namedNotebookIsCreatedInsideWorkspace() {
        var created = postJson("/api/notes", Map.of("workspace", "alpha", "notebook", "Runbooks", "title", "t", "content", "c"));
        assertThat((String) read(created, "$.notebook")).isEqualTo("Runbooks");
        var again = postJson("/api/notes", Map.of("workspace", "alpha", "notebook", "RUNBOOKS", "title", "t2", "content", "c"));
        assertThat(readLong(again, "$.notebookId")).isEqualTo(readLong(created, "$.notebookId"));
    }

    @Test
    void unknownSourcePromptIs404() {
        assertThat(postJson("/api/notes", Map.of("workspace", "alpha", "content", "c", "sourcePromptId", 999))).hasStatus(404);
    }

    @Test
    void blankTitleIsDerived() {
        var fromContent = postJson("/api/notes", Map.of("workspace", "alpha", "title", " ", "content", "## *Deploy* steps\nmore"));
        assertThat((String) read(fromContent, "$.title")).isEqualTo("Deploy steps");
        var fromPrompt = postJson("/api/notes", Map.of("workspace", "alpha", "content", "answer",
                "sourcePrompt", "```\ncode\n```\nHow do I `retry`?"));
        assertThat((String) read(fromPrompt, "$.title")).isEqualTo("How do I retry?");
    }

    @Test
    void blankContentRejected() {
        assertThat(postJson("/api/notes", Map.of("workspace", "alpha", "title", "t", "content", "  "))).hasStatus(400);
        assertThat(postJson("/api/notes", Map.of("workspace", "alpha", "title", "t"))).hasStatus(400);
    }

    @Test
    void promoteCopiesResponseAndPrompt() {
        long p = prompt("alpha", "How to retry?\r\n", "Use a **DLT**.\r\n", List.of("kafka"));
        var note = postJson("/api/prompts/" + p + "/promote", Map.of());
        assertThat(note).hasStatus(201);
        assertThat((String) read(note, "$.content")).isEqualTo("Use a **DLT**.\r\n");
        assertThat((String) read(note, "$.sourcePrompt")).isEqualTo("How to retry?\r\n");
        assertThat(readLong(note, "$.sourcePromptId")).isEqualTo(p);
        assertThat((String) read(note, "$.source")).isEqualTo("from-prompt");
        assertThat((String) read(note, "$.model")).isEqualTo("gpt-5.1");
        assertThat((String) read(note, "$.workspace")).isEqualTo("alpha");
        assertThat((String) read(note, "$.notebook")).isEqualTo("General");
        assertThat((List<String>) read(note, "$.tags")).containsExactly("kafka", "retry"); // the prompt's tags, incl. extracted
        assertThat((String) read(note, "$.title")).isEqualTo("How to retry?");
    }

    @Test
    void promoteWithoutPromptAndReplacementTags() {
        long p = prompt("alpha", "q", "answer", List.of("kafka"));
        var note = postJson("/api/prompts/" + p + "/promote", Map.of("includePrompt", false, "tags", List.of("Saved"),
                "notebook", "Keep", "title", "My title"));
        assertThat(note).hasStatus(201);
        assertThat((Object) read(note, "$.sourcePrompt")).isNull();
        assertThat((List<String>) read(note, "$.tags")).containsExactly("saved");
        assertThat((String) read(note, "$.notebook")).isEqualTo("Keep");
        assertThat((String) read(note, "$.title")).isEqualTo("My title");
        assertThat(postJson("/api/prompts/999/promote", Map.of())).hasStatus(404);
    }

    @Test
    void moveNoteToNamedNotebookAutoCreates() {
        long id = create("alpha", "t", "c", List.of());
        var moved = putJson("/api/notes/" + id, Map.of("notebook", "Archive"));
        assertThat(moved).hasStatusOk();
        assertThat((String) read(moved, "$.notebook")).isEqualTo("Archive");
        long beta = readLong(postJson("/api/workspaces", Map.of("name", "beta")), "$.id");
        var otherWs = putJson("/api/notes/" + id, Map.of("notebook", "Archive", "workspaceId", beta));
        assertThat((String) read(otherWs, "$.workspace")).isEqualTo("beta");
        assertThat((String) read(otherWs, "$.content")).isEqualTo("c");
    }

    @Test
    void deletingPromptKeepsPromotedNote() {
        long p = prompt("alpha", "q", "answer", List.of());
        long note = readLong(postJson("/api/prompts/" + p + "/promote", Map.of()), "$.id");
        assertThat(mvc.delete().uri("/api/prompts/" + p).exchange()).hasStatus(204);
        var got = get("/api/notes/{id}", note);
        assertThat(got).hasStatusOk();
        assertThat((Object) read(got, "$.sourcePromptId")).isNull();
        assertThat((String) read(got, "$.sourcePrompt")).isEqualTo("q");
    }

    @Test
    void noteBulkDelete() {
        long a = create("alpha", "a", "1", List.of());
        create("alpha", "b", "2", List.of());
        var ids = new java.util.ArrayList<Long>(java.util.Arrays.asList(a, a, null, 999L));
        var result = postJson("/api/notes/bulk-delete", Map.of("ids", ids));
        assertThat(readLong(result, "$.deleted")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void noteSearchCombinesFulltextAndSubstring() {
        long a = create("alpha", "Kafka setup", "Use a dead letter topic for retries", List.of("kafka"));
        long b = create("beta", "Postgres tips", "GIN indexes speed up full text search", List.of());
        long c = create("beta", "Release checklist", "Retry the deploy if kafka is down", List.of());
        long d = create("beta", "Paths", "see /usr/local/bin for binaries", List.of("ops-only"));
        long beta = jdbc.sql("select id from workspace where name = 'beta'").query(Long.class).single();

        assertThat(ids("q", "kafka")).containsExactly(a, c);
        assertThat(ids("q", "kafka", "workspaceId", Long.toString(beta))).containsExactly(c);
        assertThat(ids("q", "local/bi")).containsExactly(d);       // substring, not a word
        assertThat(ids("q", "ops-on")).containsExactly(d);         // substring over joined tags
        assertThat(ids("mode", "exact", "q", "GIN index")).containsExactly(b);
        assertThat(ids("tags", "kafka")).containsExactly(a);
        assertThat(ids()).containsExactly(d, c, b, a);
    }

    @Test
    void noteSearchFiltersByNotebook() {
        long nb = readLong(postJson("/api/notebooks", Map.of("workspace", "alpha", "name", "Design")), "$.id");
        long inDesign = readLong(postJson("/api/notes", Map.of("notebookId", nb, "title", "x", "content", "y")), "$.id");
        create("alpha", "z", "w", List.of());
        assertThat(ids("notebookId", Long.toString(nb))).containsExactly(inDesign);
        assertThat(ids("notebook", "design")).containsExactly(inDesign);
    }

    @Test
    void noteSnippetCappedAt600() {
        create("alpha", "Long", "x".repeat(1000), List.of());
        var result = mvc.get().uri("/api/notes/search").exchange();
        assertThat((String) read(result, "$.items[0].contentPreview")).hasSize(602).endsWith(" …");
        assertThat(readLong(result, "$.total")).isEqualTo(1);
        assertThat((String) read(result, "$.items[0].notebook")).isEqualTo("General");
    }

    @Test
    void updateAndDeleteNote() {
        long id = create("alpha", "Old", "old content", List.of("a"));
        var updated = putJson("/api/notes/" + id, Map.of("title", "New", "content", "new content"));
        assertThat(updated).hasStatusOk();
        assertThat((String) read(updated, "$.title")).isEqualTo("New");
        assertThat((String) read(updated, "$.content")).isEqualTo("new content");
        assertThat((List<String>) read(updated, "$.tags")).containsExactly("a");
        assertThat(putJson("/api/notes/" + id, Map.of("content", " "))).hasStatus(400);
        assertThat(putJson("/api/notes/" + id, Map.of("title", " "))).hasStatus(400);

        assertThat(mvc.delete().uri("/api/notes/" + id).exchange()).hasStatus(204);
        assertThat(get("/api/notes/{id}", id)).hasStatus(404);
    }

    @Test
    void facetsCountNoteTagsPerWorkspace() {
        create("alpha", "One", "1", List.of("a", "b"));
        create("alpha", "Two", "2", List.of("b"));
        create("beta", "Three", "3", List.of("c"));
        long alpha = jdbc.sql("select id from workspace where name = 'alpha'").query(Long.class).single();

        var facets = get("/api/notes/facets?workspaceId={id}", alpha);
        assertThat(facets).hasStatusOk();
        assertThat((List<String>) read(facets, "$.tags[*].tag")).containsExactly("b", "a");
        assertThat((List<Integer>) read(facets, "$.tags[*].count")).containsExactly(2, 1);
        assertThat((List<String>) read(get("/api/notes/facets"), "$.tags[*].tag")).containsExactly("b", "a", "c");
    }

    @Test
    void workspaceCountsIncludeNotes() {
        create("alpha", "One", "1", List.of());
        create("alpha", "Two", "2", List.of());
        var list = get("/api/workspaces");
        assertThat((List<Integer>) read(list, "$[?(@.name=='alpha')].noteCount")).containsExactly(2);
    }

    @SuppressWarnings("unused")
    private static Map<String, Object> body(Object... kv) {
        var map = new HashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
