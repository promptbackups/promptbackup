package com.kvn.promptstore.highlight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Highlights: passages of a chat someone marked to come back to, each with an optional note. The chat's text never
 * changes. A highlight keeps the passage word for word (quote), a little of the text on each side (prefix, suffix) and
 * where it starts in the text as the page shows it (position), so the page can find it again.
 */
class HighlightApiTest extends ApiTestSupport {

    private static final String QUESTION = "How do I retry a failed call?";
    private static final String ANSWER = "Use a retry with backoff for 5 tries.\n\nThen give up and log it.";

    private long chat(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "model", "claude-opus-5-5")), "$.id");
    }

    private static Map<String, Object> body(String field, String quote, String prefix, String suffix, Integer position,
            String note) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", field);
        body.put("quote", quote);
        body.put("prefix", prefix);
        body.put("suffix", suffix);
        body.put("position", position);
        body.put("note", note);
        return body;
    }

    private MvcTestResult add(long chatId, Map<String, Object> body) {
        return postJson("/api/prompts/" + chatId + "/highlights", body);
    }

    private long added(long chatId, String field, String quote, int position, String note) {
        MvcTestResult result = add(chatId, body(field, quote, "", "", position, note));
        assertThat(result).hasStatus(201);
        return readLong(result, "$.id");
    }

    private MvcTestResult ofChat(long chatId) {
        MvcTestResult result = get("/api/prompts/{id}/highlights", chatId);
        assertThat(result).hasStatusOk();
        return result;
    }

    private MvcTestResult search(String... params) {
        var request = mvc.get().uri("/api/highlights");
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

    private static void refused(MvcTestResult result, int status, String reason) {
        assertThat(result).hasStatus(status);
        assertThat((String) read(result, "$.detail")).contains(reason);
    }

    /** Moves a highlight's times back, so "newest first" and "changed later" don't depend on the clock's resolution. */
    private void madeHoursAgo(long id, int hours) {
        jdbc.sql("update highlight set created_at = now() - make_interval(hours => ?), updated_at = now() - "
                + "make_interval(hours => ?) where id = ?").params(hours, hours, id).update();
    }

    @Test
    void aHighlightKeepsThePassageWithItsPlaceAndItsNote() {
        long id = chat("alpha", QUESTION, ANSWER);

        MvcTestResult created = add(id, body("response", "retry with backoff", "Use a ", " for 5 tries.", 6,
                "Try this first"));

        assertThat(created).hasStatus(201);
        assertThat(readLong(created, "$.promptId")).isEqualTo(id);
        assertThat((String) read(created, "$.field")).isEqualTo("response");
        assertThat((String) read(created, "$.quote")).isEqualTo("retry with backoff");
        assertThat((String) read(created, "$.prefix")).isEqualTo("Use a ");
        assertThat((String) read(created, "$.suffix")).isEqualTo(" for 5 tries.");
        assertThat(readLong(created, "$.position")).isEqualTo(6);
        assertThat((String) read(created, "$.note")).isEqualTo("Try this first");
        assertThat((String) read(created, "$.createdAt")).isNotNull();
        assertThat((String) read(created, "$.updatedAt")).isEqualTo(read(created, "$.createdAt"));

        MvcTestResult listed = ofChat(id);
        assertThat(ids(listed, "$[*].id")).containsExactly(readLong(created, "$.id"));
        assertThat((String) read(listed, "$[0].quote")).isEqualTo("retry with backoff");
        assertThat((String) read(listed, "$[0].note")).isEqualTo("Try this first");
        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(ANSWER);
    }

    @Test
    void thePassageAndTheNoteAreKeptCharacterForCharacter() {
        long id = chat("alpha", QUESTION, ANSWER);
        String quote = "  naïve 🙂 retry\r\n\ttwice  ";
        String note = "  keep my  spacing\n— and this 🧪 ";

        long hl = readLong(add(id, body("prompt", quote, "a ", "🙂", 0, note)), "$.id");

        MvcTestResult listed = ofChat(id);
        assertThat(ids(listed, "$[*].id")).containsExactly(hl);
        assertThat((String) read(listed, "$[0].quote")).isEqualTo(quote);
        assertThat((String) read(listed, "$[0].note")).isEqualTo(note);
        assertThat((String) read(listed, "$[0].prefix")).isEqualTo("a ");
        assertThat((String) read(listed, "$[0].suffix")).isEqualTo("🙂");
    }

    @Test
    void aChatsHighlightsComeInTheOrderOfItsText() {
        long id = chat("alpha", QUESTION, ANSWER);
        long late = added(id, "response", "give up", 44, null);
        long question = added(id, "prompt", "failed call", 17, null);
        long early = added(id, "response", "backoff", 17, null);

        assertThat(ids(ofChat(id), "$[*].id")).containsExactly(question, early, late);
    }

    @Test
    void theNoteCanBeChangedAndTakenAway() {
        long id = chat("alpha", QUESTION, ANSWER);
        long hl = added(id, "response", "backoff", 17, null);
        madeHoursAgo(hl, 2);

        MvcTestResult changed = putJson("/api/highlights/" + hl, Map.of("note", "Worked for the payments call"));
        assertThat(changed).hasStatusOk();
        assertThat((String) read(changed, "$.note")).isEqualTo("Worked for the payments call");
        assertThat(java.time.Instant.parse(read(changed, "$.updatedAt")))
                .isAfter(java.time.Instant.parse(read(changed, "$.createdAt")));
        assertThat((String) read(ofChat(id), "$[0].note")).isEqualTo("Worked for the payments call");

        assertThat(value(putJson("/api/highlights/" + hl, Map.of("note", "")), "$.note")).isNull();
        Map<String, Object> none = new HashMap<>();
        none.put("note", null);
        assertThat(value(putJson("/api/highlights/" + hl, none), "$.note")).isNull();
        assertThat(value(ofChat(id), "$[0].note")).isNull();
        assertThat((String) read(ofChat(id), "$[0].quote")).isEqualTo("backoff");
    }

    @Test
    void removingAHighlightKeepsTheChat() {
        long id = chat("alpha", QUESTION, ANSWER);
        long hl = added(id, "response", "backoff", 17, "note");

        assertThat(mvc.delete().uri("/api/highlights/{id}", hl).exchange()).hasStatus(204);

        assertThat(ids(ofChat(id), "$[*].id")).isEmpty();
        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(ANSWER);
        assertThat(mvc.delete().uri("/api/highlights/{id}", hl).exchange()).hasStatus(404);
    }

    @Test
    void deletingAChatDeletesItsHighlights() {
        long id = chat("alpha", QUESTION, ANSWER);
        added(id, "response", "backoff", 17, null);
        added(id, "prompt", "retry", 9, "why");

        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);

        assertThat(jdbc.sql("select count(*) from highlight").query(Long.class).single()).isZero();
    }

    @Test
    void theListShowsEveryHighlightNewestFirstWithItsChat() {
        long a = chat("alpha", QUESTION, ANSWER);
        long b = chat("beta", "What is a dead letter queue?", "A queue for messages that failed too often.");
        long first = added(a, "response", "backoff", 17, null);
        long second = added(b, "response", "failed too often", 26, "DLQ");
        long third = added(a, "prompt", "failed call", 17, null);
        madeHoursAgo(first, 3);
        madeHoursAgo(second, 2);
        madeHoursAgo(third, 1);

        MvcTestResult all = search();
        assertThat(readLong(all, "$.total")).isEqualTo(3);
        assertThat(ids(all, "$.items[*].id")).containsExactly(third, second, first);
        assertThat((String) read(all, "$.items[1].workspace")).isEqualTo("beta");
        assertThat(readLong(all, "$.items[1].promptId")).isEqualTo(b);
        assertThat((String) read(all, "$.items[1].promptPreview")).isEqualTo("What is a dead letter queue?");
        assertThat((String) read(all, "$.items[1].model")).isEqualTo("claude-opus-5-5");
        assertThat((String) read(all, "$.items[1].promptCreatedAt")).isNotNull();
        assertThat((String) read(all, "$.items[1].note")).isEqualTo("DLQ");

        long alpha = readLong(all, "$.items[0].workspaceId");
        MvcTestResult onlyAlpha = search("workspaceId", String.valueOf(alpha));
        assertThat(readLong(onlyAlpha, "$.total")).isEqualTo(2);
        assertThat(ids(onlyAlpha, "$.items[*].id")).containsExactly(third, first);

        MvcTestResult secondPage = search("page", "1", "size", "2");
        assertThat(readLong(secondPage, "$.total")).isEqualTo(3);
        assertThat(ids(secondPage, "$.items[*].id")).containsExactly(first);
    }

    @Test
    void theListFindsWordsInThePassageOrInTheNote() {
        long id = chat("alpha", QUESTION, ANSWER);
        long backoff = added(id, "response", "retry with backoff", 6, "Try this FIRST");
        long giveUp = added(id, "response", "give up and log it", 44, null);
        long percent = added(id, "prompt", "100% of calls", 0, null);
        long underscore = added(id, "prompt", "1000 calls", 0, "a_b");

        assertThat(ids(search("q", "BACKOFF"), "$.items[*].id")).containsExactly(backoff);
        assertThat(ids(search("q", "first"), "$.items[*].id")).containsExactly(backoff);
        assertThat(ids(search("q", "backoff first"), "$.items[*].id")).containsExactly(backoff);
        assertThat(ids(search("q", "\"give up\""), "$.items[*].id")).containsExactly(giveUp);
        assertThat(ids(search("q", "100%"), "$.items[*].id")).containsExactly(percent);
        assertThat(ids(search("q", "a_"), "$.items[*].id")).containsExactly(underscore);
        assertThat(readLong(search("q", "nowhere"), "$.total")).isZero();
    }

    @Test
    void workspacesCountTheirHighlights() {
        long a = chat("alpha", QUESTION, ANSWER);
        long b = chat("beta", "What is a dead letter queue?", "A queue for messages that failed too often.");
        chat("gamma", "Nothing marked here", "Nothing at all.");
        added(a, "response", "backoff", 17, null);
        added(a, "prompt", "retry", 9, null);
        added(b, "response", "failed", 26, null);

        MvcTestResult workspaces = get("/api/workspaces");
        assertThat(ids(workspaces, "$[?(@.name == 'alpha')].highlightCount")).containsExactly(2L);
        assertThat(ids(workspaces, "$[?(@.name == 'beta')].highlightCount")).containsExactly(1L);
        assertThat(ids(workspaces, "$[?(@.name == 'gamma')].highlightCount")).containsExactly(0L);
    }

    @Test
    void longTextAroundThePassageIsCutNotRefused() {
        long id = chat("alpha", QUESTION, ANSWER);
        // 64 units from either end would split the emoji in two
        String before = "b".repeat(36) + "🙂" + "b".repeat(63);
        String after = "a".repeat(63) + "🙂" + "a".repeat(36);

        MvcTestResult created = add(id, body("response", "backoff", before, after, 17, null));

        assertThat(created).hasStatus(201);
        String prefix = read(created, "$.prefix");
        String suffix = read(created, "$.suffix");
        assertThat(prefix.length()).isLessThanOrEqualTo(HighlightService.MAX_CONTEXT);
        assertThat(before).endsWith(prefix);
        assertThat(suffix.length()).isLessThanOrEqualTo(HighlightService.MAX_CONTEXT);
        assertThat(after).startsWith(suffix);
        assertThat(Character.isLowSurrogate(prefix.charAt(0))).isFalse();
        assertThat(Character.isHighSurrogate(suffix.charAt(suffix.length() - 1))).isFalse();
    }

    @Test
    void badHighlightsAreRefusedInPlainWords() {
        long id = chat("alpha", QUESTION, ANSWER);

        refused(add(id, body("title", "backoff", "", "", 17, null)), 400, "\"prompt\" or \"response\"");
        refused(add(id, body(null, "backoff", "", "", 17, null)), 400, "\"prompt\" or \"response\"");
        refused(add(id, body("response", "", "", "", 17, null)), 400, "text to highlight");
        refused(add(id, body("response", " \n ", "", "", 17, null)), 400, "text to highlight");
        refused(add(id, body("response", "x".repeat(HighlightService.MAX_QUOTE + 1), "", "", 0, null)), 400,
                "at most 20,000 characters");
        refused(add(id, body("response", "backoff", "", "", -1, null)), 400, "position");
        refused(add(id, body("response", "backoff", "", "", null, null)), 400, "position");
        refused(add(id, body("response", "backoff", "", "", 17, "n".repeat(HighlightService.MAX_NOTE + 1))), 400,
                "at most 10,000 characters");
        refused(add(id, body("response", "back\u0000off", "", "", 17, null)), 400, "NUL");
        refused(add(999_999, body("response", "backoff", "", "", 17, null)), 404, "999999");

        long hl = added(id, "response", "backoff", 17, null);
        refused(putJson("/api/highlights/" + hl, Map.of("note", "n".repeat(HighlightService.MAX_NOTE + 1))), 400,
                "at most 10,000 characters");
        refused(putJson("/api/highlights/999999", Map.of("note", "x")), 404, "999999");
        assertThat(ids(ofChat(id), "$[*].id")).containsExactly(hl);
        assertThat(get("/api/prompts/{id}/highlights", 999_999)).hasStatus(404);
    }

    @Test
    void aChatTakesAtMost500Highlights() {
        long id = chat("alpha", QUESTION, ANSWER);
        jdbc.sql("insert into highlight(prompt_id, field, quote, position) "
                + "select ?, 'response', 'backoff', g from generate_series(1, ?) g")
                .params(id, HighlightService.MAX_PER_CHAT).update();

        refused(add(id, body("response", "retry", "", "", 6, null)), 400, "500 highlights");
        long other = chat("alpha", "Another question", "Another answer");
        assertThat(add(other, body("response", "Another", "", "", 0, null))).hasStatus(201);
    }

    @Test
    void highlightsTravelWithBackups() throws Exception {
        long id = chat("alpha", QUESTION, ANSWER);
        long hl = readLong(add(id, body("response", "retry with backoff", "Use a ", " for 5 tries.", 6, "Try first")),
                "$.id");
        added(id, "prompt", "failed call", 17, null);
        madeHoursAgo(hl, 5);
        MvcTestResult before = ofChat(id);
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace RESTART IDENTITY CASCADE").update();

        MvcTestResult restored = mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export)
                .exchange();

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.highlightsImported")).isEqualTo(2);
        assertThat(readLong(restored, "$.highlightsSkipped")).isZero();
        long chatId = readLong(search(), "$.items[0].promptId");
        MvcTestResult after = ofChat(chatId);
        for (String path : List.of("$[*].field", "$[*].quote", "$[*].prefix", "$[*].suffix", "$[*].position",
                "$[*].note", "$[*].createdAt", "$[*].updatedAt")) {
            assertThat(list(after, path)).as(path).isEqualTo(list(before, path));
        }

        MvcTestResult again = mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export)
                .exchange();
        assertThat(readLong(again, "$.highlightsImported")).isZero();
        assertThat(readLong(again, "$.highlightsSkipped")).isEqualTo(2);
        assertThat(ids(ofChat(chatId), "$[*].id")).hasSize(2);
    }
}
