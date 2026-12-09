package com.kvn.promptstore.highlight;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * A mark can stop holding: a decision that was replaced or reversed, an open question that was answered, a dead end
 * worth trying again. Its user says so on the mark, which stays, with when it stopped holding ({@code outdatedAt}), as
 * history: the chat never changes. The list shows what still holds first; making the mark something else starts it
 * afresh; the state travels with backups and comes back from Recently deleted.
 */
class NoLongerHoldsApiTest extends ApiTestSupport {

    private static final String QUESTION = "Which database should the shop use?";
    private static final String ANSWER = "Go with Postgres 17. Keep the retry at 3. Is a read replica needed yet?";

    private long chat(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "model", "claude-opus-5-5")), "$.id");
    }

    private long added(long chatId, String field, String quote, int position, String note, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", field);
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("note", note);
        body.put("kind", kind);
        MvcTestResult result = postJson("/api/prompts/" + chatId + "/highlights", body);
        assertThat(result).hasStatus(201);
        return readLong(result, "$.id");
    }

    private long added(long chatId, String quote, int position, String kind) {
        return added(chatId, "response", quote, position, null, kind);
    }

    private MvcTestResult outdated(long id, Boolean outdated) {
        Map<String, Object> body = new HashMap<>();
        body.put("outdated", outdated);
        return putJson("/api/highlights/" + id + "/outdated", body);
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
    void aDecisionCanBeMarkedAsNoLongerHoldingAndHoldAgain() {
        long id = chat("shop", QUESTION, ANSWER);
        long hl = added(id, "response", "Go with Postgres 17.", 0, "Signed off", "decision");
        madeHoursAgo(hl, 2);

        MvcTestResult ended = outdated(hl, true);

        assertThat(ended).hasStatusOk();
        assertThat((String) read(ended, "$.kind")).isEqualTo("decision");
        assertThat((String) read(ended, "$.note")).isEqualTo("Signed off");
        Instant since = Instant.parse(read(ended, "$.outdatedAt"));
        assertThat(since).isBetween(Instant.now().minus(Duration.ofMinutes(1)), Instant.now().plusSeconds(1));
        assertThat(Instant.parse(read(ended, "$.updatedAt"))).isAfter(Instant.parse(read(ended, "$.createdAt")));
        assertThat((String) read(get("/api/prompts/{id}/highlights", id), "$[0].outdatedAt"))
                .isEqualTo(since.toString());
        // said again, it keeps the day it first stopped holding
        assertThat((String) read(outdated(hl, true), "$.outdatedAt")).isEqualTo(since.toString());

        MvcTestResult holds = outdated(hl, false);
        assertThat(holds).hasStatusOk();
        assertThat(value(holds, "$.outdatedAt")).isNull();
        assertThat((String) read(holds, "$.kind")).isEqualTo("decision");
        assertThat(value(get("/api/prompts/{id}/highlights", id), "$[0].outdatedAt")).isNull();
        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(ANSWER); // the chat as it was
    }

    @Test
    void anOpenQuestionCanBeAnsweredAndADeadEndCanBeTriedAgain() {
        long id = chat("shop", QUESTION, ANSWER);
        long open = added(id, "Is a read replica needed yet?", 42, "question");
        long dead = added(id, "Keep the retry at 3.", 21, "dead_end");

        assertThat(outdated(open, true)).hasStatusOk();
        assertThat(outdated(dead, true)).hasStatusOk();

        MvcTestResult marks = get("/api/prompts/{id}/highlights", id);
        assertThat(list(marks, "$[*].kind")).containsExactly("dead_end", "question");
        assertThat(list(marks, "$[*].outdatedAt")).doesNotContainNull().hasSize(2);
    }

    @Test
    void onlyADecisionAnOpenQuestionOrADeadEndCanStopHolding() {
        long id = chat("shop", QUESTION, ANSWER);
        long plain = added(id, "Keep the retry at 3.", 21, null);

        refused(outdated(plain, true), 400, "plain highlight", "decision", "open question", "dead end");
        assertThat(value(get("/api/prompts/{id}/highlights", id), "$[0].outdatedAt")).isNull();
        assertThat(outdated(plain, false)).hasStatusOk(); // nothing to take back: as it was
        refused(outdated(999_999, true), 404, "999999");
        refused(outdated(plain, null), 400, "outdated", "true", "false");
    }

    @Test
    void makingAMarkSomethingElseStartsItAfresh() {
        long id = chat("shop", QUESTION, ANSWER);
        long hl = added(id, "Go with Postgres 17.", 0, "decision");
        String since = read(outdated(hl, true), "$.outdatedAt");

        assertThat((String) read(kind(hl, "decision"), "$.outdatedAt")).isEqualTo(since); // the same: nothing changes
        MvcTestResult deadEnd = kind(hl, "dead_end"); // the decision that failed is now ruled out, and that holds
        assertThat((String) read(deadEnd, "$.kind")).isEqualTo("dead_end");
        assertThat(value(deadEnd, "$.outdatedAt")).isNull();

        outdated(hl, true);
        MvcTestResult plain = kind(hl, null);
        assertThat(value(plain, "$.kind")).isNull();
        assertThat(value(plain, "$.outdatedAt")).isNull();
    }

    @Test
    void theListShowsWhatStillHoldsFirstAndCanLeaveTheRestOut() {
        long id = chat("shop", QUESTION, ANSWER);
        long plain = added(id, "prompt", "Which database", 0, null, null);
        long decided = added(id, "Go with Postgres 17.", 0, "decision");
        long dead = added(id, "Keep the retry at 3.", 21, "dead_end");
        long open = added(id, "Is a read replica needed yet?", 42, "question");
        madeHoursAgo(decided, 4);
        madeHoursAgo(open, 3);
        madeHoursAgo(dead, 2);
        madeHoursAgo(plain, 1);
        outdated(dead, true); // the newest of the record: it goes after what still holds

        assertThat(ids(list("/api/highlights"), "$.items[*].id")).containsExactly(plain, open, decided, dead);
        MvcTestResult record = list("/api/highlights", "kind", "decision,question,dead_end");
        assertThat(ids(record, "$.items[*].id")).containsExactly(open, decided, dead);
        List<Object> since = list(record, "$.items[*].outdatedAt");
        assertThat(since).hasSize(3);
        assertThat(since.subList(0, 2)).containsOnlyNulls();
        assertThat(since.get(2)).isNotNull();
        MvcTestResult holding = list("/api/highlights", "outdated", "false");
        assertThat(readLong(holding, "$.total")).isEqualTo(3);
        assertThat(ids(holding, "$.items[*].id")).containsExactly(plain, open, decided);
        assertThat(readLong(list("/api/highlights", "kind", "dead_end", "outdated", "false"), "$.total")).isZero();
        assertThat(readLong(list("/api/highlights", "outdated", "true"), "$.total")).isEqualTo(4);

        // a note of them and Continue in a new chat read them in the order of the text, each saying whether it holds
        MvcTestResult gathered = list("/api/highlights/gather");
        assertThat(ids(gathered, "$.items[*].id")).containsExactly(plain, decided, dead, open);
        assertThat(value(gathered, "$.items[2].outdatedAt")).isNotNull();
        assertThat(ids(list("/api/highlights/gather", "outdated", "false"), "$.items[*].id"))
                .containsExactly(plain, decided, open);
        MvcTestResult carried = list("/api/prompts/" + id + "/thread/highlights", "kind", "decision,question,dead_end");
        assertThat(ids(carried, "$.items[*].id")).containsExactly(decided, dead, open);
        assertThat(value(carried, "$.items[1].outdatedAt")).isNotNull();
        assertThat(value(carried, "$.items[0].outdatedAt")).isNull();
    }

    @Test
    void theListFindsWhatStillHoldsFirstByAnIndexNotBySortingEveryHighlight() {
        // over 60,000 made-up marks its first page took 22 ms sorting all of them, 0.5 ms from this index
        String index = jdbc.sql("select indexdef from pg_indexes where indexname = 'ix_highlight_holding'")
                .query(String.class).single();
        assertThat(index).contains("(outdated_at IS NOT NULL)", "created_at DESC", "id DESC");
    }

    @Test
    void whenAMarkStoppedHoldingTravelsWithBackups() throws Exception {
        long id = chat("shop", QUESTION, ANSWER);
        long decided = added(id, "Go with Postgres 17.", 0, "decision");
        added(id, "Is a read replica needed yet?", 42, "question");
        String since = read(outdated(decided, true), "$.outdatedAt");
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace RESTART IDENTITY CASCADE").update();

        assertThat(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export).exchange())
                .hasStatusOk();

        long chatId = readLong(list("/api/highlights"), "$.items[0].promptId");
        MvcTestResult marks = get("/api/prompts/{id}/highlights", chatId);
        assertThat(list(marks, "$[*].kind")).containsExactly("decision", "question");
        assertThat((String) read(marks, "$[0].outdatedAt")).isEqualTo(since);
        assertThat(value(marks, "$[1].outdatedAt")).isNull();
    }

    @Test
    void aMarkOfAKindThisVersionDoesNotKnowComesBackPlainAndHolding() throws Exception {
        long id = chat("shop", QUESTION, ANSWER);
        long decided = added(id, "Go with Postgres 17.", 0, "decision");
        outdated(decided, true);
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace RESTART IDENTITY CASCADE").update();
        // as a newer version might write it: a kind this one doesn't know, with when it stopped holding
        byte[] newer = gzip(gunzip(export).replace("\"kind\":\"decision\"", "\"kind\":\"assumption\""));

        assertThat(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(newer).exchange())
                .hasStatusOk();

        long chatId = readLong(list("/api/highlights"), "$.items[0].promptId");
        MvcTestResult marks = get("/api/prompts/{id}/highlights", chatId);
        assertThat(value(marks, "$[0].kind")).isNull();
        assertThat(value(marks, "$[0].outdatedAt")).isNull();
    }

    @Test
    void aMarkThatNoLongerHoldsComesBackSoFromRecentlyDeleted() {
        long id = chat("shop", QUESTION, ANSWER);
        long decided = added(id, "Go with Postgres 17.", 0, "decision");
        added(id, "Is a read replica needed yet?", 42, "question");
        String since = read(outdated(decided, true), "$.outdatedAt");
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);

        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(id)))).hasStatusOk();

        MvcTestResult marks = get("/api/prompts/{id}/highlights", id);
        assertThat((String) read(marks, "$[0].outdatedAt")).isEqualTo(since);
        assertThat(value(marks, "$[1].outdatedAt")).isNull();
    }

    private static String gunzip(byte[] data) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
            zip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }
}
