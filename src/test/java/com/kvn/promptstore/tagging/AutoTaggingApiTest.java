package com.kvn.promptstore.tagging;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.PromptService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Tags worked out from the text: on save, on edit, and by the backfill for older rows. */
class AutoTaggingApiTest extends ApiTestSupport {

    private static final String PROMPT = "How do I retry a failed Kafka message in Spring Boot?";
    private static final String RESPONSE = "Use @RetryableTopic. Spring Boot creates the retry topics; Kafka keeps the order.";

    private long backup(List<String> tags) {
        return readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", PROMPT, "response", RESPONSE,
                "model", "claude-opus-5-5", "tags", tags)), "$.id");
    }

    @SuppressWarnings("unchecked")
    private List<String> tags(String uri, long id) {
        return list(get(uri, id), "$.tags");
    }

    private List<String> autoTags(String table, long id) {
        return jdbc.sql("select auto_tags from " + table + " where id = ?").param(id)
                .query((rs, n) -> List.of((String[]) rs.getArray(1).getArray())).single();
    }

    private short version(String table, long id) {
        return jdbc.sql("select tagged_version from " + table + " where id = ?").param(id).query(Short.class).single();
    }

    @Test
    void aNewPromptKeepsItsTagsAndGetsTagsFromItsText() {
        long id = backup(List.of("Orders"));
        assertThat(tags("/api/prompts/{id}", id)).startsWith("orders").contains("kafka", "retry", "spring-boot");
        assertThat(autoTags("prompt_entry", id)).contains("kafka", "retry", "spring-boot").doesNotContain("orders");
        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.VERSION);
    }

    @Test
    void extractedTagsShowInTheTagFilterAndSearch() {
        backup(List.of());
        var facets = get("/api/prompts/facets");
        assertThat(list(facets, "$.tags[*].tag")).contains("kafka", "retry", "spring-boot");
        var found = get("/api/prompts/search?tags=kafka&tags=retry");
        assertThat((Integer) read(found, "$.total")).isEqualTo(1);
    }

    @Test
    void tagsSetByHandAreKeptExactlyFromThenOn() {
        long id = backup(List.of());
        assertThat(putJson("/api/prompts/" + id, Map.of("tags", List.of("Mine")))).hasStatusOk();
        assertThat(tags("/api/prompts/{id}", id)).containsExactly("mine");
        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.CHOSEN);

        // a later text edit leaves hand-set tags alone, and the backfill skips the row
        assertThat(putJson("/api/prompts/" + id, Map.of("prompt", "Docker compose for Postgres?"))).hasStatusOk();
        assertThat(tags("/api/prompts/{id}", id)).containsExactly("mine");
        assertThat(getBean(PromptService.class).tagUntagged(200)).isZero();
    }

    @Test
    void editingTheTextRedoesOnlyTheAutomaticTags() {
        long id = backup(List.of("orders"));
        assertThat(putJson("/api/prompts/" + id, Map.of("prompt", "Docker compose for Postgres?",
                "response", "Put Postgres in docker compose with a volume."))).hasStatusOk();
        assertThat(tags("/api/prompts/{id}", id)).startsWith("orders").contains("docker", "postgres")
                .doesNotContain("kafka", "retry");
        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.VERSION);
    }

    @Test
    void anEditFormSendingTheTagsBackUnchangedKeepsThemAutomatic() {
        long id = backup(List.of("orders"));
        List<String> shown = tags("/api/prompts/{id}", id); // what the edit form displays and sends back
        assertThat(putJson("/api/prompts/" + id, Map.of("tags", shown, "prompt", "Docker compose for Postgres?",
                "response", "Put Postgres in docker compose with a volume."))).hasStatusOk();
        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.VERSION);
        assertThat(tags("/api/prompts/{id}", id)).startsWith("orders").contains("docker", "postgres")
                .doesNotContain("kafka", "retry");
        assertThat(autoTags("prompt_entry", id)).doesNotContain("orders");
    }

    @Test
    void savingAPromptAsANoteCarriesOnlyItsChosenTagsAsChosen() {
        long id = backup(List.of("orders"));
        List<String> shown = tags("/api/prompts/{id}", id); // the promote form pre-fills every tag
        var note = postJson("/api/prompts/" + id + "/promote", Map.of("tags", shown));
        assertThat(note).hasStatus(201);
        long noteId = readLong(note, "$.id");
        assertThat(tags("/api/notes/{id}", noteId)).startsWith("orders");
        assertThat(autoTags("note", noteId)).doesNotContain("orders");
        assertThat(version("note", noteId)).isEqualTo(Tagging.VERSION);
    }

    @Test
    void aBackupRestoreKeepsWhichTagsWereAutomaticAndWhichHandSet() {
        long auto = backup(List.of("orders"));
        long mine = readLong(postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "Docker or Podman?",
                "response", "Either.")), "$.id");
        assertThat(putJson("/api/prompts/" + mine, Map.of("tags", List.of()))).hasStatusOk(); // cleared by hand
        List<String> autoBefore = autoTags("prompt_entry", auto);

        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(export).exchange()).hasStatusOk();

        long autoAgain = idOf(PROMPT);
        assertThat(autoTags("prompt_entry", autoAgain)).isEqualTo(autoBefore);
        assertThat(version("prompt_entry", autoAgain)).isEqualTo(Tagging.VERSION);
        long mineAgain = idOf("Docker or Podman?");
        assertThat(tags("/api/prompts/{id}", mineAgain)).isEmpty();
        assertThat(version("prompt_entry", mineAgain)).isEqualTo(Tagging.CHOSEN);
        // nothing left for the backfill: it must not add tags to the item cleared by hand
        assertThat(getBean(PromptService.class).tagUntagged(200)).isZero();
    }

    @Test
    void anExportFromBeforeAutomaticTagsIsTaggedAfterTheRestore() {
        String old = """
                {"format":"promptbackup-export","version":2,"exportedAt":"2026-01-01T00:00:00Z",
                 "workspaces":[{"id":1,"name":"alpha"}],
                 "prompts":[{"id":1,"workspaceId":1,"prompt":"Kafka retry?","response":"Use a DLT.","tags":["mine"]}]}""";
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON).content(old).exchange())
                .hasStatusOk();
        long id = idOf("Kafka retry?");
        assertThat(version("prompt_entry", id)).isZero();
        assertThat(getBean(PromptService.class).tagUntagged(200)).isEqualTo(1);
        assertThat(tags("/api/prompts/{id}", id)).startsWith("mine").contains("kafka");
    }

    private long idOf(String prompt) {
        return jdbc.sql("select id from prompt_entry where prompt = ?").param(prompt).query(Long.class).single();
    }

    @Test
    void theBackfillTagsOlderPromptsWithoutTouchingTheirDates() {
        long wsId = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        long id = jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, tags, content_hash, created_at, updated_at)
                values (?, ?, ?, '{kafka}', 'h1', '2026-01-02T03:04:05Z', '2026-01-02T03:04:05Z') returning id""")
                .params(wsId, "Kafka consumer lag in Grafana?",
                        "Graph the lag in Grafana from Prometheus; Prometheus scrapes the Kafka exporter.")
                .query(Long.class).single();
        assertThat(version("prompt_entry", id)).isZero();

        PromptService prompts = getBean(PromptService.class);
        assertThat(prompts.tagUntagged(200)).isEqualTo(1);
        assertThat(tags("/api/prompts/{id}", id)).startsWith("kafka").contains("grafana", "prometheus");
        assertThat(autoTags("prompt_entry", id)).doesNotContain("kafka");
        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.VERSION);
        assertThat(jdbc.sql("select updated_at = '2026-01-02T03:04:05Z' from prompt_entry where id = ?").param(id)
                .query(Boolean.class).single()).isTrue();
        assertThat(prompts.tagUntagged(200)).isZero();
    }

    @Test
    void aLineThatOnceCrashedTheExtractorNeverStopsTheBackfill() {
        long wsId = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        String sha = "0123456789abcdef".repeat(4);
        String crash = "![" + "a".repeat(100_000) + "\n![kite](/api/attachments/" + sha + "/kite.png)";
        long bad = insertUntagged(wsId, crash, "h-bad");
        long good = insertUntagged(wsId, "Kafka consumer lag in Grafana?", "h-good");

        PromptService prompts = getBean(PromptService.class);
        assertThat(prompts.tagUntagged(200)).isEqualTo(2);
        assertThat(version("prompt_entry", bad)).isEqualTo(Tagging.VERSION);
        assertThat(version("prompt_entry", good)).isEqualTo(Tagging.VERSION);
        assertThat(tags("/api/prompts/{id}", good)).contains("kafka", "grafana");
        assertThat(prompts.tagUntagged(200)).isZero();
    }

    @Test
    void chatsTaggedBeforePicturesWereSkippedAreTaggedAgainKeepingTheTagsAPersonChose() {
        long wsId = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        String sha = "0123456789abcdef".repeat(4);
        String prompt = "![IMG_0042.jpg](/api/attachments/" + sha + "/IMG_0042.jpg)\n\nWhy is my Kafka consumer lag "
                + "growing in Grafana?";
        // as version 1 tagged it, when the words of a picture's link still counted
        long id = jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, tags, auto_tags, tagged_version, content_hash,
                                         updated_at)
                values (?, ?, '', '{mine,img,jpg,kafka}', '{img,jpg,kafka}', 1, 'h-pic', '2026-01-02T03:04:05Z')
                returning id""").params(wsId, prompt).query(Long.class).single();

        PromptService prompts = getBean(PromptService.class);
        assertThat(Tagging.VERSION).isGreaterThan((short) 1);
        assertThat(prompts.tagUntagged(200)).isEqualTo(1);

        assertThat(version("prompt_entry", id)).isEqualTo(Tagging.VERSION);
        assertThat(tags("/api/prompts/{id}", id)).startsWith("mine").contains("kafka", "grafana")
                .doesNotContain("img", "jpg", "attachments", "api");
        assertThat(jdbc.sql("select updated_at = '2026-01-02T03:04:05Z' from prompt_entry where id = ?").param(id)
                .query(Boolean.class).single()).isTrue();
        assertThat(prompts.tagUntagged(200)).isZero();
    }

    private long insertUntagged(long wsId, String prompt, String hash) {
        return jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, tags, content_hash)
                values (?, ?, '', '{}', ?) returning id""").params(wsId, prompt, hash).query(Long.class).single();
    }

    @Test
    void notesGetTagsFromTheirTitleAndContentToo() {
        long id = readLong(postJson("/api/notes", Map.of("workspace", "alpha", "title", "Kubernetes rollout",
                "content", "Roll back with kubectl rollout undo; Helm keeps the history.", "tags", List.of("ops"))), "$.id");
        assertThat(tags("/api/notes/{id}", id)).startsWith("ops").contains("kubernetes");

        assertThat(putJson("/api/notes/" + id, Map.of("tags", List.of("ops")))).hasStatusOk();
        assertThat(tags("/api/notes/{id}", id)).containsExactly("ops");

        long nbId = jdbc.sql("select notebook_id from note where id = ?").param(id).query(Long.class).single();
        long wsId = jdbc.sql("select workspace_id from note where id = ?").param(id).query(Long.class).single();
        long old = jdbc.sql("""
                insert into note(workspace_id, notebook_id, title, content, tags)
                values (?, ?, 'Redis cache', 'Redis with a TTL per key.', '{}') returning id""")
                .params(wsId, nbId).query(Long.class).single();
        assertThat(getBean(NoteService.class).tagUntagged(200)).isEqualTo(1);
        assertThat(tags("/api/notes/{id}", old)).contains("redis", "caching");
    }
}
