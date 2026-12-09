package com.kvn.promptstore.highlight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * A highlight can say what the passage is to its project: a decision (what was settled), an open question (what is
 * still to settle) or a dead end (what was tried or ruled out, not to be tried again); one without a kind is a plain
 * highlight, as every highlight made before kinds existed. The list and a note of them can keep to one kind or to
 * several: a project's record of decisions, open questions and dead ends, each dated and with the chat it came from.
 */
class HighlightKindApiTest extends ApiTestSupport {

    private static final String QUESTION = "Which database should the shop use?";
    private static final String ANSWER = "Go with Postgres 17. Keep the retry at 3. Is a read replica needed yet?";

    private long chat(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "model", "claude-opus-5-5")), "$.id");
    }

    private MvcTestResult add(long chatId, String quote, int position, String note, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("note", note);
        body.put("kind", kind);
        return postJson("/api/prompts/" + chatId + "/highlights", body);
    }

    private long added(long chatId, String quote, int position, String note, String kind) {
        MvcTestResult result = add(chatId, quote, position, note, kind);
        assertThat(result).hasStatus(201);
        return readLong(result, "$.id");
    }

    private MvcTestResult kind(long id, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("kind", kind);
        return putJson("/api/highlights/" + id + "/kind", body);
    }

    private MvcTestResult list(String uri, String... params) {
        var request = mvc.get().uri(uri);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        List<Number> ids = list(result, path);
        return ids.stream().map(Number::longValue).toList();
    }

    private static void refused(MvcTestResult result, int status, String... reasons) {
        assertThat(result).hasStatus(status);
        assertThat((String) read(result, "$.detail")).contains(reasons);
    }

    private void madeHoursAgo(long id, int hours) {
        jdbc.sql("update highlight set created_at = now() - make_interval(hours => ?), updated_at = now() - "
                + "make_interval(hours => ?) where id = ?").params(hours, hours, id).update();
    }

    @Test
    void aPassageCanBeMarkedAsADecisionOrAnOpenQuestion() {
        long id = chat("shop", QUESTION, ANSWER);

        MvcTestResult decision = add(id, "Go with Postgres 17.", 0, null, "decision");
        MvcTestResult question = add(id, "Is a read replica needed yet?", 42, "Ask ops", "question");
        MvcTestResult plain = add(id, "Keep the retry at 3.", 21, null, null);

        assertThat(decision).hasStatus(201);
        assertThat((String) read(decision, "$.kind")).isEqualTo("decision");
        assertThat((String) read(question, "$.kind")).isEqualTo("question");
        assertThat((String) read(question, "$.note")).isEqualTo("Ask ops");
        assertThat(value(plain, "$.kind")).isNull();
        MvcTestResult listed = get("/api/prompts/{id}/highlights", id);
        assertThat(list(listed, "$[*].kind")).containsExactly("decision", null, "question"); // in the order of the text
        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(ANSWER);
    }

    @Test
    void theKindCanBeChangedOrTakenAwayAndTheNoteStays() {
        long id = chat("shop", QUESTION, ANSWER);
        long hl = added(id, "Keep the retry at 3.", 21, "Agreed with ops", null);
        madeHoursAgo(hl, 2);

        MvcTestResult decided = kind(hl, "decision");
        assertThat(decided).hasStatusOk();
        assertThat((String) read(decided, "$.kind")).isEqualTo("decision");
        assertThat((String) read(decided, "$.note")).isEqualTo("Agreed with ops");
        assertThat(java.time.Instant.parse(read(decided, "$.updatedAt")))
                .isAfter(java.time.Instant.parse(read(decided, "$.createdAt")));

        assertThat((String) read(kind(hl, "question"), "$.kind")).isEqualTo("question");
        // changing the note keeps the kind, changing the kind keeps the note
        assertThat((String) read(putJson("/api/highlights/" + hl, Map.of("note", "Still open")), "$.kind"))
                .isEqualTo("question");
        MvcTestResult plain = kind(hl, null);
        assertThat(value(plain, "$.kind")).isNull();
        assertThat((String) read(plain, "$.note")).isEqualTo("Still open");
        assertThat(value(kind(hl, ""), "$.kind")).isNull();
        assertThat(value(get("/api/prompts/{id}/highlights", id), "$[0].kind")).isNull();
    }

    @Test
    void anUnknownKindIsRefusedInPlainWords() {
        long id = chat("shop", QUESTION, ANSWER);

        refused(add(id, "Go with Postgres 17.", 0, null, "todo"), 400, "\"decision\"", "\"question\"", "\"dead_end\"",
                "\"todo\"");
        refused(add(id, "Go with Postgres 17.", 0, null, "Decision"), 400, "\"decision\"");
        refused(add(id, "Go with Postgres 17.", 0, null, "dead end"), 400, "\"dead_end\"", "\"dead end\"");
        long hl = added(id, "Go with Postgres 17.", 0, null, null);
        refused(kind(hl, "maybe"), 400, "\"decision\"", "\"question\"", "\"dead_end\"");
        refused(kind(999_999, "decision"), 404, "999999");
        refused(list("/api/highlights", "kind", "idea"), 400, "\"decision\"", "\"question\"", "\"dead_end\"",
                "\"decision,question,dead_end\"");
        refused(list("/api/highlights/gather", "kind", "idea"), 400, "\"decision\"", "\"question\"", "\"dead_end\"");
        assertThat(value(get("/api/prompts/{id}/highlights", id), "$[0].kind")).isNull();
    }

    @Test
    void theListKeepsToDecisionsOrOpenQuestionsOrBothNewestFirst() {
        long shop = chat("shop", QUESTION, ANSWER);
        long other = chat("blog", "Which theme?", "Use the light theme. Do we need comments?");
        long decided = added(shop, "Go with Postgres 17.", 0, null, "decision");
        long open = added(shop, "Is a read replica needed yet?", 42, null, "question");
        long plain = added(shop, "Keep the retry at 3.", 21, null, null);
        long elsewhere = added(other, "Use the light theme.", 0, null, "decision");
        madeHoursAgo(decided, 4);
        madeHoursAgo(open, 3);
        madeHoursAgo(plain, 2);
        madeHoursAgo(elsewhere, 1);

        MvcTestResult decisions = list("/api/highlights", "kind", "decision");
        assertThat(decisions).hasStatusOk();
        assertThat(readLong(decisions, "$.total")).isEqualTo(2);
        assertThat(ids(decisions, "$.items[*].id")).containsExactly(elsewhere, decided);
        assertThat(list(decisions, "$.items[*].kind")).containsOnly("decision");
        assertThat(ids(list("/api/highlights", "kind", "question"), "$.items[*].id")).containsExactly(open);
        assertThat(ids(list("/api/highlights", "kind", "decision,question"), "$.items[*].id"))
                .containsExactly(elsewhere, open, decided);
        assertThat(ids(list("/api/highlights", "kind", "decision", "kind", "question"), "$.items[*].id"))
                .containsExactly(elsewhere, open, decided);
        assertThat(readLong(list("/api/highlights"), "$.total")).isEqualTo(4);
        assertThat(list(list("/api/highlights"), "$.items[*].kind")).containsExactly("decision", null, "question",
                "decision");

        long shopId = readLong(get("/api/prompts/{id}", shop), "$.workspaceId");
        MvcTestResult shopRecord = list("/api/highlights", "kind", "decision,question", "workspaceId",
                String.valueOf(shopId), "q", "postgres");
        assertThat(ids(shopRecord, "$.items[*].id")).containsExactly(decided);
    }

    @Test
    void aNoteOfThemKeepsToTheKindsAskedForInTheOrderOfTheChats() {
        long shop = chat("shop", QUESTION, ANSWER);
        long decided = added(shop, "Go with Postgres 17.", 0, null, "decision");
        long open = added(shop, "Is a read replica needed yet?", 42, null, "question");
        added(shop, "Keep the retry at 3.", 21, null, null);

        MvcTestResult record = list("/api/highlights/gather", "kind", "decision,question");
        assertThat(record).hasStatusOk();
        assertThat(ids(record, "$.items[*].id")).containsExactly(decided, open);
        assertThat(list(record, "$.items[*].kind")).containsExactly("decision", "question");
        assertThat(readLong(record, "$.chats")).isEqualTo(1);
        assertThat(ids(list("/api/highlights/gather", "kind", "question"), "$.items[*].id")).containsExactly(open);
        assertThat(readLong(list("/api/highlights/gather"), "$.chats")).isEqualTo(1);
        assertThat(ids(list("/api/highlights/gather"), "$.items[*].id")).hasSize(3);
    }

    @Test
    void kindsComeBackWithAChatRestoredFromRecentlyDeleted() {
        long id = chat("shop", QUESTION, ANSWER);
        added(id, "Go with Postgres 17.", 0, null, "decision");
        added(id, "Keep the retry at 3.", 21, null, "dead_end");
        added(id, "Is a read replica needed yet?", 42, null, "question");
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);
        assertThat(readLong(list("/api/highlights"), "$.total")).isZero();

        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(id)))).hasStatusOk();

        assertThat(list(get("/api/prompts/{id}/highlights", id), "$[*].kind")).containsExactly("decision", "dead_end",
                "question");
    }

    @Test
    void aPassageCanBeMarkedAsADeadEndWhatWasTriedOrRuledOut() {
        long id = chat("shop", QUESTION, ANSWER);

        MvcTestResult dead = add(id, "Keep the retry at 3.", 21, "Tried it: the queue backed up", "dead_end");
        long hl = added(id, "Go with Postgres 17.", 0, null, null);

        assertThat(dead).hasStatus(201);
        assertThat((String) read(dead, "$.kind")).isEqualTo("dead_end");
        assertThat((String) read(dead, "$.note")).isEqualTo("Tried it: the queue backed up");
        assertThat((String) read(kind(hl, "dead_end"), "$.kind")).isEqualTo("dead_end");
        assertThat((String) read(kind(hl, "decision"), "$.kind")).isEqualTo("decision");
        assertThat(list(get("/api/prompts/{id}/highlights", id), "$[*].kind")).containsExactly("decision", "dead_end");
        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(ANSWER);
    }

    @Test
    void aProjectsRecordIsItsDecisionsOpenQuestionsAndDeadEnds() {
        long shop = chat("shop", QUESTION, ANSWER);
        long decided = added(shop, "Go with Postgres 17.", 0, null, "decision");
        long dead = added(shop, "Keep the retry at 3.", 21, "The queue backed up", "dead_end");
        long open = added(shop, "Is a read replica needed yet?", 42, null, "question");
        added(chat("blog", "Which theme?", "Use the light theme."), "Use the light theme.", 0, null, null);
        madeHoursAgo(decided, 3);
        madeHoursAgo(dead, 2);
        madeHoursAgo(open, 1);

        MvcTestResult deadEnds = list("/api/highlights", "kind", "dead_end");
        assertThat(deadEnds).hasStatusOk();
        assertThat(ids(deadEnds, "$.items[*].id")).containsExactly(dead);
        assertThat(ids(list("/api/highlights", "kind", "decision,question,dead_end"), "$.items[*].id"))
                .containsExactly(open, dead, decided);
        assertThat(ids(list("/api/highlights", "kind", "decision,dead_end"), "$.items[*].id"))
                .containsExactly(dead, decided);
        assertThat(readLong(list("/api/highlights"), "$.total")).isEqualTo(4);

        MvcTestResult note = list("/api/highlights/gather", "kind", "decision,question,dead_end");
        assertThat(ids(note, "$.items[*].id")).containsExactly(decided, dead, open); // in the order of the text
        MvcTestResult carried = list("/api/prompts/" + shop + "/thread/highlights", "kind",
                "decision,question,dead_end");
        assertThat(carried).hasStatusOk();
        assertThat(list(carried, "$.items[*].kind")).containsExactly("decision", "dead_end", "question");
    }

    @Test
    void theDatabaseStillRefusesAKindItDoesNotKnow() {
        long id = chat("shop", QUESTION, ANSWER);
        long hl = added(id, "Keep the retry at 3.", 21, null, "dead_end");

        assertThatThrownBy(() -> jdbc.sql("update highlight set kind = 'todo' where id = ?").param(hl).update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThat(jdbc.sql("select kind from highlight where id = ?").param(hl).query(String.class).single())
                .isEqualTo("dead_end");
    }

    @Test
    void deadEndsTravelWithBackups() throws Exception {
        long id = chat("shop", QUESTION, ANSWER);
        added(id, "Keep the retry at 3.", 21, "The queue backed up", "dead_end");
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace RESTART IDENTITY CASCADE").update();

        MvcTestResult restored = mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export)
                .exchange();

        assertThat(restored).hasStatusOk();
        MvcTestResult listed = list("/api/highlights", "kind", "dead_end");
        assertThat(list(listed, "$.items[*].note")).containsExactly("The queue backed up");
    }

    @Test
    void kindsTravelWithBackups() throws Exception {
        long id = chat("shop", QUESTION, ANSWER);
        added(id, "Go with Postgres 17.", 0, "Signed off", "decision");
        added(id, "Is a read replica needed yet?", 42, null, "question");
        added(id, "Keep the retry at 3.", 21, null, null);
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace RESTART IDENTITY CASCADE").update();

        MvcTestResult restored = mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export)
                .exchange();

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.highlightsImported")).isEqualTo(3);
        long chatId = readLong(list("/api/highlights"), "$.items[0].promptId");
        assertThat(list(get("/api/prompts/{id}/highlights", chatId), "$[*].kind"))
                .containsExactly("decision", null, "question");
    }
}
