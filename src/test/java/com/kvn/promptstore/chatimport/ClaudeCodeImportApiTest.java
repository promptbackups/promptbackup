package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Importing a Claude Code session file (.jsonl from the .claude/projects folder) through the page's endpoint. */
class ClaudeCodeImportApiTest extends ApiTestSupport {

    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");
    private static final String CWD = "C:\\work\\shop-api";

    private String line(String type, Instant at, String body) {
        return "{\"parentUuid\":null,\"isSidechain\":false,\"userType\":\"external\",\"cwd\":" + quote(CWD)
                + ",\"sessionId\":\"s-1\",\"version\":\"2.1.0\",\"type\":\"" + type + "\",\"uuid\":\"u-" + at
                + "\",\"timestamp\":\"" + at + "\"" + body + "}";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private String prompt(Instant at, String text) {
        return line("user", at, ",\"message\":{\"role\":\"user\",\"content\":" + quote(text) + "}");
    }

    private String text(Instant at, String text) {
        return line("assistant", at, ",\"message\":{\"id\":\"m\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                + "\"content\":[{\"type\":\"text\",\"text\":" + quote(text) + "}]}");
    }

    private String backup(Instant at, String id) {
        return line("assistant", at, ",\"message\":{\"id\":\"m\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                + "\"content\":[{\"type\":\"tool_use\",\"id\":\"" + id + "\",\"name\":\"mcp__prompt-backup__backup_prompt\","
                + "\"input\":{}}]}") + "\n" + line("user", at, ",\"toolUseResult\":\"ok\",\"message\":{\"role\":\"user\","
                + "\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"" + id + "\",\"content\":\"Saved\"}]}");
    }

    private String turnEnd(Instant at) {
        return line("system", at, ",\"subtype\":\"turn_duration\",\"durationMs\":900");
    }

    /** Three typed messages; Claude Code saved the second itself through PromptBackup's connection. */
    private byte[] session(Instant start) {
        return String.join("\n",
                "{\"type\":\"summary\",\"summary\":\"Checkout bug\",\"leafUuid\":\"u-1\"}",
                prompt(start, "Why does checkout fail?"),
                text(start.plusSeconds(5), "The cart id is null."),
                turnEnd(start.plusSeconds(6)),
                prompt(start.plusSeconds(60), "Fix it"),
                text(start.plusSeconds(70), "Fixed."),
                backup(start.plusSeconds(71), "b1"),
                turnEnd(start.plusSeconds(72)),
                prompt(start.plusSeconds(120), "Add a test"),
                text(start.plusSeconds(130), "Added CheckoutTest."),
                turnEnd(start.plusSeconds(131))).getBytes(StandardCharsets.UTF_8);
    }

    private MvcTestResult upload(String workspace, byte[] body) {
        var request = mvc.post().uri("/api/import/chats").contentType(NDJSON).content(body);
        return (workspace == null ? request : request.param("workspace", workspace)).exchange();
    }

    @Test
    void importsASessionIntoItsProjectWorkspaceOnce() {
        Instant start = Instant.parse("2026-03-01T09:00:00.250Z");

        MvcTestResult first = upload(null, session(start));

        assertThat(first).hasStatusOk();
        assertThat((String) read(first, "$.service")).isEqualTo("Claude Code");
        assertThat((String) read(first, "$.workspace")).isEqualTo("shop-api");
        assertThat(readLong(first, "$.chats")).isEqualTo(1);
        assertThat(readLong(first, "$.exchanges")).isEqualTo(3);
        assertThat(readLong(first, "$.added")).isEqualTo(2);
        assertThat(readLong(first, "$.savedByTool")).isEqualTo(1);
        assertThat(readLong(first, "$.inProgress")).isZero();
        assertThat(readLong(first, "$.alreadyThere")).isZero();

        List<Map<String, Object>> rows = jdbc.sql("""
                select p.prompt, p.response, p.model, p.source, p.conversation_id, p.created_at, w.path
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where w.name = 'shop-api' order by p.created_at""").query().listOfRows();
        assertThat(rows).extracting(r -> r.get("prompt")).containsExactly("Why does checkout fail?", "Add a test");
        assertThat(rows.getFirst()).containsEntry("response", "The cart id is null.")
                .containsEntry("model", "claude-opus-5-5").containsEntry("source", "claude-code-import")
                .containsEntry("conversation_id", "s-1").containsEntry("path", CWD);
        assertThat(((java.sql.Timestamp) rows.getFirst().get("created_at")).toInstant()).isEqualTo(start);

        MvcTestResult again = upload(null, session(start));
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aChatSavedAnotherWayDuringTheExchangeIsNotAddedAgain() {
        Instant start = Instant.parse("2026-03-03T09:00:00Z");
        // saved while the first exchange ran (by a hook, say), worded with other spaces and case
        assertThat(postJson("/api/prompts", Map.of("workspace", "Shop-API", "prompt", "why does  checkout\nFAIL?",
                "response", "Saved by a hook", "source", "claude-code-hook", "capturedAt", start.plusSeconds(30))))
                .hasStatus(201);
        // the same question as the third exchange, but asked two days later, or in another project: other chats
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", "Add a test",
                "response", "Another day", "capturedAt", start.plusSeconds(2 * 86_400)))).hasStatus(201);
        assertThat(postJson("/api/prompts", Map.of("workspace", "blog", "prompt", "Add a test",
                "response", "Another project", "capturedAt", start.plusSeconds(125)))).hasStatus(201);

        MvcTestResult result = upload(null, session(start));

        assertThat(readLong(result, "$.exchanges")).isEqualTo(3);
        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(result, "$.savedByTool")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select prompt from prompt_entry where source = 'claude-code-import'").query(String.class)
                .list()).containsExactly("Add a test");
    }

    private void saved(String prompt, String response, String source, String conversation, Instant at) {
        Map<String, Object> chat = new java.util.HashMap<>(Map.of("workspace", "shop-api", "prompt", prompt,
                "response", response, "source", source, "capturedAt", at));
        if (conversation != null) {
            chat.put("conversationId", conversation);
        }
        assertThat(postJson("/api/prompts", chat)).hasStatus(201);
    }

    @Test
    void onlyClaudeCodesOwnChatOrThisSessionsEarlierImportCountsAsThere() {
        Instant start = Instant.parse("2026-03-04T09:00:00Z");
        String question = "Why does the checkout fail on Mondays?";
        // while the exchanges ran: Copilot's import of its own "yes" and Copilot's "yes" over MCP; the same question
        // asked of Copilot side by side (with and without a source), added by hand, in two exports and in another
        // session's import
        saved("yes", "Copilot carried on.", "copilot-import", "s-y", start.minusSeconds(30));
        saved("yes", "Saved by Copilot", "copilot-mcp", null, start.plusSeconds(3));
        saved(question, "Copilot's answer", "copilot-mcp", null, start.plusSeconds(61));
        saved(question, "Saved without a source", "mcp", null, start.plusSeconds(61));
        saved(question, "Added by hand", "manual", null, start.plusSeconds(61));
        saved(question, "ChatGPT's answer", "chatgpt-export", null, start.plusSeconds(62));
        saved(question, "Claude's answer", "claude-export", null, start.plusSeconds(63));
        saved(question, "Another session's answer", "claude-code-import", "s-other", start.plusSeconds(64));
        java.util.function.Function<String, byte[]> session = answer -> String.join("\n",
                prompt(start, "yes"), text(start.plusSeconds(5), "Claude carried on."), turnEnd(start.plusSeconds(6)),
                prompt(start.plusSeconds(60), question), text(start.plusSeconds(70), answer),
                turnEnd(start.plusSeconds(71))).getBytes(StandardCharsets.UTF_8);

        MvcTestResult first = upload(null, session.apply("Only on Mondays the cache is cold."));

        assertThat(readLong(first, "$.added")).isEqualTo(2);
        assertThat(readLong(first, "$.alreadyThere")).isZero();
        // imported again with the answer worded otherwise: this session's own chat is still the one
        MvcTestResult again = upload(null, session.apply("On Mondays the cache starts cold."));
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
        assertThat(jdbc.sql("select response from prompt_entry where conversation_id = 's-1' order by created_at")
                .query(String.class).list()).containsExactly("Claude carried on.", "Only on Mondays the cache is cold.");
    }

    @Test
    void aShortQuestionCountsAsThereWhenClaudeCodeSavedIt() {
        Instant start = Instant.parse("2026-03-04T10:00:00Z");
        // Claude Code's own, worded otherwise: over MCP (its source in any case), and by the old Stop hook; Copilot's
        // "ok" isn't this one
        saved("go on", "Saved by Claude Code", "claude-code-mcp", null, start.plusSeconds(3));
        saved("do it", "Saved by the Stop hook", "claude-code-hook", "s-1", start.plusSeconds(23));
        saved("ok", "Saved by Copilot", "copilot-mcp", null, start.plusSeconds(43));
        saved("carry on", "Saved by Claude Code, its source in capitals", "Claude-Code-MCP", null, start.plusSeconds(63));
        byte[] session = String.join("\n",
                prompt(start, "go on"), text(start.plusSeconds(1), "Going on."), turnEnd(start.plusSeconds(2)),
                prompt(start.plusSeconds(20), "do it"), text(start.plusSeconds(21), "Done."),
                turnEnd(start.plusSeconds(22)),
                prompt(start.plusSeconds(40), "ok"), text(start.plusSeconds(41), "Fine."), turnEnd(start.plusSeconds(42)),
                prompt(start.plusSeconds(60), "carry on"), text(start.plusSeconds(61), "Carrying on."),
                turnEnd(start.plusSeconds(62))).getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, session);

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(3);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select prompt from prompt_entry where source = 'claude-code-import'").query(String.class)
                .list()).containsExactly("ok");
    }

    @Test
    void anAnswerHoldingANullCharacterIsLeftOutAndTheNextExchangeSaved() {
        Instant start = Instant.parse("2026-03-05T09:00:00Z");
        // U+0000 as the session file holds it: the JSON escape
        byte[] session = String.join("\n", prompt(start, "Why does checkout fail on Mondays?"),
                text(start.plusSeconds(5), "Because@NUL of a cold cache.").replace("@NUL", "\\u0000"),
                turnEnd(start.plusSeconds(6)),
                prompt(start.plusSeconds(60), "And on Tuesdays?"), text(start.plusSeconds(65), "It works."),
                turnEnd(start.plusSeconds(66))).getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, session);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.skipped")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select prompt from prompt_entry").query(String.class).list())
                .containsExactly("And on Tuesdays?");
    }

    @Test
    void anExchangeOfASessionIdHoldingANullCharacterIsSavedWithoutOneAndOnlyOnce() {
        Instant start = Instant.parse("2026-03-06T10:00:00Z");
        byte[] session = String.join("\n", prompt(start, "Why does checkout fail on Mondays?"),
                text(start.plusSeconds(5), "A cold cache."), turnEnd(start.plusSeconds(6)))
                .replace("\"sessionId\":\"s-1\"", "\"sessionId\":\"s-@NUL1\"").replace("@NUL", "\\u0000")
                .getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, session);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select w.name || ' ' || coalesce(p.conversation_id, '-') from prompt_entry p "
                + "join workspace w on w.id = p.workspace_id").query(String.class).list()).containsExactly("shop-api -");
        assertThat(readLong(upload(null, session), "$.added")).isZero();
    }

    @Test
    void aTitleOrModelHoldingANullCharacterIsLeftOutAndTheExchangeSaved() {
        Instant start = Instant.parse("2026-03-06T12:00:00Z");
        byte[] session = String.join("\n",
                "{\"type\":\"custom-title\",\"customTitle\":\"Check@NULout\",\"sessionId\":\"s-1\"}",
                prompt(start, "Why does checkout fail on Mondays?"), text(start.plusSeconds(5), "A cold cache."),
                turnEnd(start.plusSeconds(6))).replace("claude-opus-5-5", "claude@NULopus").replace("@NUL", "\\u0000")
                .getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, session);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select conversation_id || ' ' || coalesce(conversation_title, '-') || ' '"
                + " || coalesce(model, '-') from prompt_entry").query(String.class).list()).containsExactly("s-1 - -");
    }

    @Test
    void aSessionWhoseFolderHoldsANullCharacterGoesWhereOneWithoutAFolderDoes() {
        Instant start = Instant.parse("2026-03-06T11:00:00Z");
        String session = String.join("\n", prompt(start, "Why does checkout fail on Mondays?"),
                text(start.plusSeconds(5), "A cold cache."), turnEnd(start.plusSeconds(6)));
        // in the folder's name, and in a folder above it
        for (String folder : List.of("shop@NUL-api", "work@NUL\\\\shop-api")) {
            MvcTestResult result = upload(null, session.replace("work\\\\shop-api", folder).replace("@NUL", "\\u0000")
                    .getBytes(StandardCharsets.UTF_8));

            assertThat(result).hasStatusOk();
            assertThat((String) read(result, "$.workspace")).isEqualTo("Claude Code");
        }
        assertThat(jdbc.sql("select w.name || ' ' || coalesce(w.path, '-') from prompt_entry p "
                + "join workspace w on w.id = p.workspace_id").query(String.class).list())
                .containsExactly("Claude Code -");
    }

    @Test
    void aSessionIdHoldingANullCharacterStillFindsTheChatClaudeCodeSaved() {
        Instant start = Instant.parse("2026-03-06T09:00:00Z");
        String question = "Why does checkout fail on Mondays?";
        saved(question, "Saved by Claude Code", "claude-code-mcp", null, start.plusSeconds(3));
        byte[] session = String.join("\n", prompt(start, question), text(start.plusSeconds(5), "A cold cache."),
                turnEnd(start.plusSeconds(6))).replace("\"sessionId\":\"s-1\"", "\"sessionId\":\"s-\\u00001\"")
                .getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, session);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isZero();
    }

    @Test
    void aChosenWorkspaceWins() {
        MvcTestResult result = upload(" Archive ", session(Instant.parse("2026-03-02T10:00:00Z")));

        assertThat(result).hasStatusOk();
        assertThat((String) read(result, "$.workspace")).isEqualTo("Archive");
        assertThat(jdbc.sql("select count(*) from prompt_entry p join workspace w on w.id = p.workspace_id "
                + "where w.name = 'Archive'").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void theTurnStillRunningWaitsForTheNextImport() {
        Instant start = Instant.now().minus(10, ChronoUnit.MINUTES);
        byte[] running = String.join("\n", prompt(start, "First"), text(start.plusSeconds(1), "One."),
                turnEnd(start.plusSeconds(2)), prompt(start.plusSeconds(3), "Second"),
                text(start.plusSeconds(4), "Working on it…")).getBytes(StandardCharsets.UTF_8);

        MvcTestResult result = upload(null, running);

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.inProgress")).isEqualTo(1);
        assertThat(readLong(result, "$.exchanges")).isEqualTo(2);
    }

    @Test
    void aChatGptImportCountsNothingFromClaudeCode() {
        String claude = """
                [{"uuid": "k1", "name": "Essay", "created_at": "2026-02-01T09:00:00Z", "chat_messages": [
                  {"uuid": "m1", "sender": "human", "created_at": "2026-02-01T09:00:01Z",
                   "content": [{"type": "text", "text": "Outline an essay"}]}]}]""";

        MvcTestResult result = mvc.post().uri("/api/import/chats").contentType(MediaType.APPLICATION_JSON)
                .content(claude.getBytes(StandardCharsets.UTF_8)).exchange();

        assertThat((String) read(result, "$.service")).isEqualTo("Claude");
        assertThat(readLong(result, "$.savedByTool")).isZero();
        assertThat(readLong(result, "$.inProgress")).isZero();
    }

    @Test
    void explainsALineFileThatIsNotASession() {
        byte[] history = "{\"display\":\"fix it\",\"timestamp\":1767225600000,\"project\":\"C:\\\\w\"}\n"
                .getBytes(StandardCharsets.UTF_8);

        assertThat(upload(null, history)).hasStatus(400).bodyJson().extractingPath("$.detail").asString()
                .contains("Claude Code session");
    }
}
