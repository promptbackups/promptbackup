package com.kvn.promptstore.secret;

import static com.kvn.promptstore.secret.SecretsTest.made;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The "Keys and passwords" check: keys and passwords pasted into saved chats are found when an exchange is saved or
 * edited (older ones in the background), listed without ever sending the value itself, and either blanked out in the
 * text (it becomes a note like {@code [OpenAI API key removed]}) or marked "not a secret", which is remembered for every
 * chat.
 */
class SecretApiTest extends ApiTestSupport {

    private static final String OPENAI = "sk-proj-" + made(100);
    private static final String PASSWORD = "Qz7" + made(9);
    private static final String GITHUB = "ghp_" + made(36);

    private static final String QUESTION = "Why does my app fail? My settings:\nDB_PASSWORD=" + PASSWORD + "\nport=5432";
    private static final String ANSWER = "Set the key first:\n\n```bash\nexport OPENAI_API_KEY=" + OPENAI
            + "\n```\n\nThen restart the app.";

    private long answer(String workspace, String prompt, String response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "claude-opus-5-5");
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult list(String query, Object... vars) {
        MvcTestResult result = get("/api/secrets" + query, vars);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Integer> ids() {
        return read(list(""), "$.items[*].id");
    }

    private long count() {
        MvcTestResult summary = get("/api/secrets/summary");
        assertThat(summary).hasStatusOk();
        return readLong(summary, "$.count");
    }

    private String response(long promptId) {
        return read(get("/api/prompts/{id}", promptId), "$.response");
    }

    private SecretService service() {
        return getBean(SecretService.class);
    }

    @Test
    void savingAChatFindsItsKeysAndListsThemWithoutTheValues() {
        long id = answer("alpha", QUESTION, ANSWER);
        MvcTestResult result = list("");
        assertThat(readLong(result, "$.total")).isEqualTo(2);
        assertThat(readLong(result, "$.answers")).isEqualTo(1);
        assertThat(readLong(result, "$.pending")).isZero();
        assertThat(list(result, "$.items[*].kind")).containsExactly("password", "openai-key");
        assertThat(list(result, "$.items[*].field")).containsExactly("prompt", "response");
        assertThat(list(result, "$.items[*].label")).containsExactly("Password", "OpenAI API key");
        assertThat(list(result, "$.items[*].hint"))
                .containsExactly("Qz…", "sk-p…" + OPENAI.substring(OPENAI.length() - 4));
        assertThat(list(result, "$.items[*].before")).containsExactly("DB_PASSWORD=", "export OPENAI_API_KEY=");
        assertThat(list(result, "$.items[*].after")).containsExactly("", "");
        assertThat(list(result, "$.items[*].length")).containsExactly(PASSWORD.length(), OPENAI.length());
        assertThat(list(result, "$.items[*].promptId")).containsOnly((int) id);
        assertThat(list(result, "$.items[*].workspace")).containsOnly("alpha");
        assertThat(list(result, "$.items[*].question")).containsOnly("Why does my app fail? My settings:");
        // the values themselves never leave the server through this list
        assertThat(body(result)).doesNotContain(PASSWORD).doesNotContain(OPENAI).doesNotContain(OPENAI.substring(0, 20));

        MvcTestResult summary = get("/api/secrets/summary");
        assertThat(readLong(summary, "$.count")).isEqualTo(2);
        assertThat(readLong(summary, "$.answers")).isEqualTo(1);
        assertThat(readLong(summary, "$.pending")).isZero();
    }

    @Test
    void theQuestionShownWithAFindingNeverShowsAKeyEither() {
        String other = "glpat-" + made(20);
        answer("alpha", "\n  My token is " + GITHUB + " (and " + other + ") and it fails\nwhy?", "Revoke it now.");
        MvcTestResult result = list("");
        assertThat(list(result, "$.items[*].question"))
                .containsOnly("My token is ••• (and •••) and it fails");
        assertThat(body(result)).doesNotContain(GITHUB).doesNotContain(other);

        String longQuestion = "Explain " + "this ".repeat(60) + "with " + GITHUB;
        answer("beta", longQuestion, "ok");
        assertThat(list(list("?workspaceId={id}",
                (list(get("/api/workspaces"), "$[?(@.name == 'beta')].id")).getFirst()), "$.items[*].question"))
                .containsOnly(longQuestion.substring(0, SecretService.QUESTION_CHARS) + "…");
    }

    @Test
    void aChatWithoutKeysAddsNothing() {
        answer("alpha", "How do I list files?", "Use `ls -la`. For a password, read it from an environment variable.");
        assertThat(count()).isZero();
        assertThat(ids()).isEmpty();
    }

    @Test
    void blankingOutReplacesOnlyTheValueWithANote() {
        long id = answer("alpha", QUESTION, ANSWER);
        assertThat(putJson("/api/prompts/" + id + "/star", Map.of())).hasStatusOk();
        int openai = ids().get(1);

        MvcTestResult done = postJson("/api/secrets/redact", Map.of("ids", List.of(openai)));
        assertThat(done).hasStatusOk();
        assertThat(readLong(done, "$.removed")).isEqualTo(1);
        assertThat(readLong(done, "$.answers")).isEqualTo(1);
        assertThat(readLong(done, "$.skipped")).isZero();

        assertThat(response(id)).isEqualTo(ANSWER.replace(OPENAI, "[OpenAI API key removed]"));
        MvcTestResult entry = get("/api/prompts/{id}", id);
        assertThat((String) read(entry, "$.prompt")).isEqualTo(QUESTION); // the other one is still there
        assertThat((String) read(entry, "$.model")).isEqualTo("claude-opus-5-5");
        assertThat((String) read(entry, "$.starredAt")).isNotNull();
        assertThat(list(list(""), "$.items[*].kind")).containsExactly("password");
        assertThat(count()).isEqualTo(1);
    }

    /** Highlights the passage [start, end) of a chat's answer, with the 32 characters around it, as the page does. */
    private long highlight(long chatId, String text, int start, int end, String note) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("field", "response");
        body.put("quote", text.substring(start, end));
        body.put("prefix", text.substring(Math.max(0, start - 32), start));
        body.put("suffix", text.substring(end, Math.min(text.length(), end + 32)));
        body.put("position", start);
        body.put("note", note);
        MvcTestResult saved = postJson("/api/prompts/" + chatId + "/highlights", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    @Test
    void blankingOutAKeyTakesItOutOfHighlightsToo() {
        String answer = "Set it like this: OPENAI_API_KEY=" + OPENAI + " and restart the server now.";
        long id = answer("alpha", "How do I set the key?", answer);
        int key = answer.indexOf(OPENAI);
        int after = key + OPENAI.length();
        highlight(id, answer, key - "OPENAI_API_KEY=".length(), after + " and".length(), null);
        highlight(id, answer, answer.indexOf("restart"), answer.length(), "Remember this");
        highlight(id, answer, after - 6, after + " and".length(), null); // starts inside the key

        assertThat(postJson("/api/secrets/redact", Map.of("ids", ids()))).hasStatusOk();

        String removed = "[OpenAI API key removed]";
        MvcTestResult marks = get("/api/prompts/{id}/highlights", id);
        assertThat(marks).hasStatusOk();
        List<String> quotes = list(marks, "$[*].quote");
        List<String> prefixes = list(marks, "$[*].prefix");
        List<String> notes = list(marks, "$[*].note");
        assertThat(quotes).containsExactly("OPENAI_API_KEY=" + removed + " and", removed + " and",
                "restart the server now.");
        assertThat(prefixes).containsExactly("Set it like this: ", removed, removed + " and ");
        assertThat(notes).containsExactly(null, null, "Remember this");
        String all = body(marks);
        for (int i = 0; i + 6 <= OPENAI.length(); i++) {
            assertThat(all).doesNotContain(OPENAI.substring(i, i + 6));
        }
    }

    @Test
    void blankingOutEverythingAtOnce() {
        long first = answer("alpha", QUESTION, ANSWER);
        long second = answer("beta", "My token is " + GITHUB + " and it fails", "Never share a token: revoke it now.");
        assertThat(ids()).hasSize(3);

        MvcTestResult done = postJson("/api/secrets/redact", Map.of("ids", ids()));
        assertThat(readLong(done, "$.removed")).isEqualTo(3);
        assertThat(readLong(done, "$.answers")).isEqualTo(2);
        assertThat(count()).isZero();
        assertThat((String) read(get("/api/prompts/{id}", first), "$.prompt"))
                .isEqualTo(QUESTION.replace(PASSWORD, "[password removed]"));
        assertThat((String) read(get("/api/prompts/{id}", second), "$.prompt"))
                .isEqualTo("My token is [GitHub token removed] and it fails");
    }

    /** A password as an answer repeats it, or a name holds it: nothing there says that it is one. */
    private static final String COPIED = "Kj7#" + made(8);
    private static final String NOTE = "[password removed]";

    private long turn(String workspace, String conversation, String name, String prompt, String response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("conversationId", conversation);
        body.put("conversationTitle", name);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private String prompt(long promptId) {
        return read(get("/api/prompts/{id}", promptId), "$.prompt");
    }

    private String name(long promptId) {
        return read(get("/api/prompts/{id}", promptId), "$.conversationTitle");
    }

    private MvcTestResult blankOutAll() {
        MvcTestResult done = postJson("/api/secrets/redact", Map.of("ids", ids()));
        assertThat(done).hasStatusOk();
        return done;
    }

    @Test
    void blankingOutAPasswordAlsoBlanksItsCopiesInTheAnswerAndTheName() {
        String question = "the db password=" + COPIED + " fails to connect";
        String answer = "Try again. " + COPIED + " looks too short.\r\n  x" + COPIED + " is a longer word.  ";
        long id = turn("alpha", "c1", "Login fails for " + COPIED, question, answer);
        assertThat(ids()).hasSize(1); // only the question says it is a password

        MvcTestResult done = blankOutAll();

        assertThat(readLong(done, "$.removed")).isEqualTo(1);
        assertThat(readLong(done, "$.answers")).isEqualTo(1);
        assertThat(readLong(done, "$.skipped")).isZero();
        assertThat(prompt(id)).isEqualTo("the db password=" + NOTE + " fails to connect");
        assertThat(response(id))
                .isEqualTo("Try again. " + NOTE + " looks too short.\r\n  x" + COPIED + " is a longer word.  ");
        assertThat(name(id)).isEqualTo("Login fails for " + NOTE);
        assertThat(count()).isZero();
    }

    @Test
    void itsCopiesInTheRestOfTheConversationGoTooAndNoOthers() {
        String said = "Is " + COPIED + " the right one?";
        long first = turn("alpha", "c1", "DB login", "the db password=" + COPIED + " fails", "Let me look.");
        long later = turn("alpha", "c1", "DB login", "still failing", said);
        long other = turn("alpha", "c2", "DB login", "hello", "I saw " + COPIED + " somewhere.");
        long elsewhere = turn("beta", "c1", "About " + COPIED, "hello", "I saw " + COPIED + " too.");
        highlight(later, said, 0, said.length(), "asked about " + COPIED);

        MvcTestResult done = blankOutAll();

        assertThat(readLong(done, "$.removed")).isEqualTo(1);
        assertThat(response(later)).isEqualTo("Is " + NOTE + " the right one?");
        assertThat(prompt(first)).isEqualTo("the db password=" + NOTE + " fails");
        assertThat(response(other)).isEqualTo("I saw " + COPIED + " somewhere.");
        assertThat(response(elsewhere)).isEqualTo("I saw " + COPIED + " too.");
        assertThat(name(elsewhere)).isEqualTo("About " + COPIED);
        assertThat(body(get("/api/prompts/{id}/highlights", later))).doesNotContain(COPIED).contains(NOTE);
    }

    /** Replacing these wherever they stand could damage ordinary text, so they go only where they were found. */
    @ParameterizedTest
    @ValueSource(strings = {"a1#x9", "swordfish", "welcome!", "abcdefghijklmnop", "base64-encoded",
            "input1.value;"})
    void aShortOrWordLikeValueIsNotBlankedElsewhere(String password) {
        String answer = "it is " + password + " here";
        long id = turn("alpha", "c1", "about " + password, "amqp://app:" + password + "@db", answer);

        assertThat(readLong(blankOutAll(), "$.removed")).isEqualTo(1);

        assertThat(prompt(id)).isEqualTo("amqp://app:" + NOTE + "@db");
        assertThat(response(id)).isEqualTo(answer);
        assertThat(name(id)).isEqualTo("about " + password);
    }

    @Test
    void severalAtOnceTheLongestFirstAsOneValueMayStandInsideAnother() {
        String app = "Zq7x" + made(6);
        String admin = app + "-tail9";
        long first = turn("alpha", "c1", "Passwords", "DB_PASSWORD=" + app, "ok");
        long second = turn("alpha", "c1", "Passwords", "ADMIN_PASSWORD=" + admin, "done");
        long third = turn("alpha", "c1", "Passwords", "which?", "use " + admin + " for admin, " + app + " for the app");

        MvcTestResult done = blankOutAll();

        assertThat(readLong(done, "$.removed")).isEqualTo(2);
        assertThat(readLong(done, "$.answers")).isEqualTo(2);
        assertThat(prompt(first)).isEqualTo("DB_PASSWORD=" + NOTE);
        assertThat(prompt(second)).isEqualTo("ADMIN_PASSWORD=" + NOTE);
        assertThat(response(third)).isEqualTo("use " + NOTE + " for admin, " + NOTE + " for the app");
    }

    @Test
    void aNameThatHoldsTheValueWithoutItsMarksOrCutShortIsBlankedToo() {
        String marked = "Kj7_pQ2v_" + made(6);
        long first = turn("alpha", "c1", "why " + marked.replace("_", "") + " fails", "DB_PASSWORD=" + marked, "ok");
        long cut = turn("alpha", "c2", "the db refuses " + COPIED.substring(0, 7) + "…",
                "the db password=" + COPIED, "ok");
        long whole = turn("alpha", "c3", "about " + COPIED.substring(0, 7), "my password=" + COPIED, "ok");

        blankOutAll();

        assertThat(name(first)).isEqualTo("why " + NOTE + " fails");
        assertThat(name(cut)).isEqualTo("the db refuses " + NOTE + "…");
        assertThat(name(whole)).isEqualTo("about " + COPIED.substring(0, 7)); // not cut: not a part of it
    }

    /** Saying so is all that can be done: the same chat, blanked out, is already saved. */
    @Test
    void aCopyThatCannotBeBlankedOutIsCountedAsSkipped() {
        turn("alpha", "c1", "Retry", "the db password=" + COPIED, "ok");
        turn("alpha", "c1", "Retry", "again", "with " + NOTE);
        long copy = turn("alpha", "c1", "Retry", "again", "with " + COPIED);

        MvcTestResult done = blankOutAll();

        assertThat(readLong(done, "$.removed")).isEqualTo(1);
        assertThat(readLong(done, "$.skipped")).isEqualTo(1);
        assertThat(response(copy)).isEqualTo("with " + COPIED);
    }

    @Test
    void notASecretIsRememberedForEveryChat() {
        answer("alpha", "Try " + GITHUB, "ok");
        answer("beta", "Again " + GITHUB, "ok");
        answer("beta", "Other " + "glpat-" + made(20), "ok");
        assertThat(count()).isEqualTo(3);
        int github = ApiTestSupport.<Integer>list(list(""), "$.items[?(@.kind == 'github-token')].id").getFirst();

        MvcTestResult ignored = mvc.post().uri("/api/secrets/{id}/ignore", github).exchange();
        assertThat(ignored).hasStatusOk();
        assertThat(readLong(ignored, "$.removed")).isEqualTo(2);
        assertThat(list(list(""), "$.items[*].kind")).containsExactly("gitlab-token");

        answer("gamma", "And once more " + GITHUB, "ok");
        assertThat(count()).isEqualTo(1);
        answer("gamma", "Different", "ok " + "ghp_" + made(40));
        assertThat(count()).isEqualTo(2);

        // a mistake can be undone: the value is flagged again wherever it is, including the chat saved since
        MvcTestResult undone = mvc.delete().uri("/api/secrets/{id}/ignore", github).exchange();
        assertThat(undone).hasStatusOk();
        assertThat(readLong(undone, "$.restored")).isEqualTo(3);
        assertThat(count()).isEqualTo(5);
    }

    @Test
    void editingAChatChecksItAgain() {
        long id = answer("alpha", "Hello", ANSWER);
        assertThat(putJson("/api/prompts/" + id, Map.of("response", "Nothing secret now"))).hasStatusOk();
        assertThat(count()).isZero();
        assertThat(putJson("/api/prompts/" + id, Map.of("response", "Use " + GITHUB))).hasStatusOk();
        assertThat(list(list(""), "$.items[*].kind")).containsExactly("github-token");
    }

    @Test
    void deletingAChatDeletesWhatWasFoundInIt() {
        long id = answer("alpha", QUESTION, ANSWER);
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);
        assertThat(count()).isZero();
    }

    @Test
    void chatsSavedBeforeTheCheckAreCheckedInTheBackground() {
        answer("alpha", QUESTION, ANSWER);
        // as an exchange saved by an older version looks: never checked
        jdbc.sql("delete from secret_finding").update();
        jdbc.sql("update prompt_entry set secret_version = 0").update();
        MvcTestResult before = get("/api/secrets/summary");
        assertThat(readLong(before, "$.count")).isZero();
        assertThat(readLong(before, "$.pending")).isEqualTo(1);

        assertThat(service().indexPending(100)).isEqualTo(1);
        MvcTestResult after = get("/api/secrets/summary");
        assertThat(readLong(after, "$.count")).isEqualTo(2);
        assertThat(readLong(after, "$.pending")).isZero();
        assertThat(service().indexPending(100)).isZero();
    }

    @Test
    void aFindingThatNoLongerMatchesItsTextIsNotBlankedOut() {
        long id = answer("alpha", "Hello", ANSWER);
        int finding = ids().getFirst();
        // the text changed under it (as if edited elsewhere): its position is no longer right
        jdbc.sql("update prompt_entry set response = 'Note. ' || response where id = ?").param(id).update();

        MvcTestResult done = postJson("/api/secrets/redact", Map.of("ids", List.of(finding)));
        assertThat(readLong(done, "$.removed")).isZero();
        assertThat(readLong(done, "$.skipped")).isEqualTo(1);
        assertThat(response(id)).isEqualTo("Note. " + ANSWER); // nothing was touched
        // and it was checked again, so the list shows it where it is now
        assertThat(list(list(""), "$.items[*].before")).containsExactly("export OPENAI_API_KEY=");
        assertThat(ids()).doesNotContain(finding);
    }

    @Test
    void theListCanBeLimitedToAWorkspace() {
        answer("alpha", QUESTION, "ok");
        answer("beta", "Try " + GITHUB, "ok");
        int beta = ApiTestSupport.<Integer>list(get("/api/workspaces"), "$[?(@.name == 'beta')].id").getFirst();
        assertThat(list(list("?workspaceId={id}", beta), "$.items[*].kind")).containsExactly("github-token");
        assertThat(readLong(list("?workspaceId={id}", beta), "$.total")).isEqualTo(1);
        assertThat(readLong(list(""), "$.total")).isEqualTo(2);
    }

    @Test
    void badRequestsAreRefusedInPlainWords() {
        MvcTestResult none = postJson("/api/secrets/redact", Map.of("ids", List.of()));
        assertThat(none).hasStatus(400);
        assertThat((String) read(none, "$.detail")).contains("Choose at least one");

        MvcTestResult tooMany = postJson("/api/secrets/redact",
                Map.of("ids", java.util.stream.LongStream.rangeClosed(1, SecretService.LIST_MAX + 1).boxed().toList()));
        assertThat(tooMany).hasStatus(400);

        MvcTestResult gone = mvc.post().uri("/api/secrets/{id}/ignore", 999_999).exchange();
        assertThat(gone).hasStatus(404);
        assertThat((String) read(gone, "$.detail")).contains("doesn't exist");
        assertThat(mvc.delete().uri("/api/secrets/{id}/ignore", 999_999).exchange()).hasStatus(404);

        // a finding that is already gone is skipped, not an error
        MvcTestResult stale = postJson("/api/secrets/redact", Map.of("ids", List.of(999_999)));
        assertThat(stale).hasStatusOk();
        assertThat(readLong(stale, "$.skipped")).isEqualTo(1);
    }
}
