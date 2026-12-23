package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.kvn.promptstore.ApiTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Import from VS Code (GitHub Copilot) through the page's endpoints: the storage folders first, then the sessions in
 * parts. Every session and folder here is made up.
 */
class CopilotImportApiTest extends ApiTestSupport {

    private static final Instant T0 = Instant.parse("2026-03-01T09:00:00Z");
    /** A file date long before now: no request in it is still being answered. */
    private static final long OLD = Instant.parse("2026-03-02T00:00:00Z").toEpochMilli();
    private static final String SHOP = "Code/User/workspaceStorage/aaa";
    private static final String BLOG = "Code/User/workspaceStorage/bbb";
    private static final String SHOP_META = "{\"folder\":\"file:///c%3A/work/shop-api\"}";
    private static final String BLOG_META = "{\"folder\":\"file:///c%3A/work/blog\"}";

    /** A session file as the page sends it: where it is, its name, its bytes (null when left out) and date. */
    private record Sent(String folder, String name, byte[] bytes, long modified, boolean transferred, String skip) {

        static Sent of(String folder, String name, String text, long modified) {
            return new Sent(folder, name, text.getBytes(StandardCharsets.UTF_8), modified, false, null);
        }

        static Sent left(String folder, String name, long size, String why) {
            return new Sent(folder, name, null, OLD, false, why);
        }
    }

    private byte[] part(Map<String, String> folders, List<Sent> files) {
        List<Map<String, Object>> listed = new ArrayList<>();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Sent f : files) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("folder", f.folder());
            entry.put("name", f.name());
            entry.put("size", f.bytes() == null ? 123_456_789L : f.bytes().length);
            entry.put("modified", f.modified());
            entry.put("transferred", f.transferred());
            entry.put("skip", f.skip());
            listed.add(entry);
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("folders", folders);
        manifest.put("files", listed);
        body.writeBytes((json.writeValueAsString(manifest) + "\n").getBytes(StandardCharsets.UTF_8));
        files.stream().filter(f -> f.bytes() != null).forEach(f -> body.writeBytes(f.bytes()));
        return body.toByteArray();
    }

    private MvcTestResult upload(byte[] body) {
        return mvc.post().uri("/api/import/copilot").contentType(MediaType.APPLICATION_OCTET_STREAM).content(body)
                .exchange();
    }

    private static long ms(Instant at) {
        return at.toEpochMilli();
    }

    /** A finished request and answer, at {@code at}, answered by {@code end}. */
    private static String request(String id, String prompt, String answerParts, Instant at, Instant end, String extra) {
        return "{\"requestId\":\"" + id + "\",\"timestamp\":" + ms(at) + ",\"message\":{\"text\":" + quote(prompt)
                + ",\"parts\":[]},\"variableData\":{\"variables\":[]},\"response\":[" + answerParts + "],"
                + "\"modelState\":{\"value\":1,\"completedAt\":" + ms(end) + "}" + (extra.isEmpty() ? "" : "," + extra)
                + "}";
    }

    private static String text(String markdown) {
        return "{\"value\":" + quote(markdown) + "}";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static String snapshot(String id, String title, String... requests) {
        return "{\"version\":3,\"sessionId\":\"" + id + "\",\"creationDate\":" + ms(T0) + ",\"customTitle\":"
                + (title == null ? "null" : quote(title)) + ",\"requests\":[" + String.join(",", requests) + "]}";
    }

    private static final String TOOL_CALL = "{\"kind\":\"toolInvocationSerialized\",\"toolId\":\"copilot_readFile\","
            + "\"invocationMessage\":\"Reading Cart.java\",\"resultDetails\":{\"output\":\"CONTENTS OF Cart.java\"},"
            + "\"toolSpecificData\":{\"kind\":\"input\",\"rawInput\":\"CONTENTS OF Cart.java\"}}";

    private static String shopSession() {
        return snapshot("s-shop", "Checkout bug",
                request("r1", "Why does checkout fail?", text("I'll look at the cart.") + "," + TOOL_CALL + ","
                        + text("The cart id is null."), T0, T0.plusSeconds(20),
                        "\"result\":{\"metadata\":{\"resolvedModel\":\"gpt-4.1-2025-04-14\"}},\"modelId\":\"copilot/auto\""),
                request("r2", "Add a test", text("Added `CartTest`."), T0.plusSeconds(60), T0.plusSeconds(90),
                        "\"modelId\":\"copilot/claude-sonnet-4\""));
    }

    private static String blogLog() {
        String request = request("r1", "Fix the RSS feed", text("Escaped the titles."), T0.plusSeconds(3600),
                T0.plusSeconds(3620), "\"modelId\":\"copilot/gpt-4.1\"");
        return "{\"kind\":0,\"v\":{\"version\":3,\"sessionId\":\"s-blog\",\"creationDate\":" + ms(T0) + ",\"requests\":[],"
                + "\"inputState\":{\"inputText\":\"\"}}}\n"
                + "{\"kind\":2,\"k\":[\"requests\"],\"v\":[" + request + "]}\n"
                + "{\"kind\":1,\"k\":[\"customTitle\"],\"v\":\"RSS\"}\n";
    }

    @Test
    void importsEachSessionIntoItsProjectsWorkspaceOnce() {
        byte[] part = part(Map.of(SHOP, SHOP_META, BLOG, BLOG_META), List.of(
                Sent.of(SHOP, "s-shop.json", shopSession(), OLD),
                Sent.of(BLOG, "s-blog.jsonl", blogLog(), OLD),
                Sent.of(null, "s-loose.json", snapshot("s-loose", null,
                        request("r1", "What is a monad?", text("A way to chain steps."), T0.plusSeconds(7200),
                                T0.plusSeconds(7210), "")), OLD)));

        MvcTestResult first = upload(part);

        assertThat(first).hasStatusOk();
        assertThat(readLong(first, "$.sessions")).isEqualTo(3);
        assertThat(readLong(first, "$.chats")).isEqualTo(4);
        assertThat(readLong(first, "$.added")).isEqualTo(4);
        assertThat(readLong(first, "$.alreadyThere")).isZero();
        assertThat(list(first, "$.workspaces")).containsExactly("shop-api", "blog", "GitHub Copilot (no folder)");

        List<Map<String, Object>> rows = jdbc.sql("""
                select w.name as workspace, w.path, p.prompt, p.response, p.model, p.source, p.conversation_id,
                       p.conversation_title, p.created_at
                from prompt_entry p join workspace w on w.id = p.workspace_id order by p.created_at""")
                .query().listOfRows();
        assertThat(rows).extracting(r -> r.get("workspace"), r -> r.get("prompt"), r -> r.get("response"),
                r -> r.get("model")).containsExactly(
                        tuple("shop-api", "Why does checkout fail?", "I'll look at the cart.\n\nThe cart id is null.",
                                "gpt-4.1-2025-04-14"),
                        tuple("shop-api", "Add a test", "Added `CartTest`.", "claude-sonnet-4"),
                        tuple("blog", "Fix the RSS feed", "Escaped the titles.", "gpt-4.1"),
                        tuple("GitHub Copilot (no folder)", "What is a monad?", "A way to chain steps.", null));
        assertThat(rows.getFirst()).containsEntry("source", "copilot-import").containsEntry("conversation_id", "s-shop")
                .containsEntry("conversation_title", "Checkout bug").containsEntry("path", "C:\\work\\shop-api");
        assertThat(((java.sql.Timestamp) rows.getFirst().get("created_at")).toInstant()).isEqualTo(T0);
        assertThat(rows.get(2)).containsEntry("conversation_title", "RSS");
        assertThat(rows).noneMatch(r -> String.valueOf(r.get("response")).contains("CONTENTS OF"));

        MvcTestResult again = upload(part);
        assertThat(readLong(again, "$.chats")).isEqualTo(4);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(4);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(4);
    }

    @Test
    void aChatCopilotSavedItselfWhileItRanIsNotAddedTwice() {
        // saved by Copilot through PromptBackup's connection while the first request ran, worded with other spaces
        assertThat(postJson("/api/prompts", Map.of("workspace", "Shop-API", "prompt", "why does  checkout\nFAIL?",
                "response", "Saved by Copilot", "source", "copilot-mcp", "capturedAt", T0.plusSeconds(15))))
                .hasStatus(201);
        // the second question, saved once the next request had started: that's another asking of it
        String session = snapshot("s-shop", null,
                request("r1", "Why does checkout fail?", text("Null cart."), T0, T0.plusSeconds(20), ""),
                request("r2", "Add a test for the empty cart", text("Added."), T0.plusSeconds(60), T0.plusSeconds(90), ""),
                request("r3", "Add a test for the empty cart", text("Added another."), T0.plusSeconds(100),
                        T0.plusSeconds(120), ""));
        assertThat(postJson("/api/prompts", Map.of("workspace", " shop-api ", "prompt", "Add a test for the empty cart",
                "response", "Saved later", "source", "copilot-mcp", "capturedAt", T0.plusSeconds(110)))).hasStatus(201);

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-shop.json", session, OLD))));

        assertThat(readLong(result, "$.chats")).isEqualTo(3);
        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select response from prompt_entry where source = 'copilot-import'").query(String.class)
                .list()).containsExactly("Added.");
    }

    // ---------------------------------------------------------------- what counts as already there

    @Test
    void theSameQuestionInAnotherSessionIsNeverTakenForThisOne() {
        // session B asked it on Tuesday and was imported first; session A asked it on Monday and went on on Wednesday,
        // and VS Code didn't say when A's answer ended
        Instant monday = T0;
        String question = "Run the whole test suite please";
        String b = snapshot("s-b", null, request("r1", question, text("All green."), monday.plusSeconds(86_400),
                monday.plusSeconds(86_460), ""));
        String a = snapshot("s-a", null,
                request("r1", question, text("Two failures."), monday, monday, "").replace(",\"completedAt\":"
                        + ms(monday), ""),
                request("r2", "Fix them", text("Fixed."), monday.plusSeconds(2 * 86_400), monday.plusSeconds(2 * 86_400 + 9),
                        ""));
        // and session C asked it five minutes after A, within A's time
        String c = snapshot("s-c", null, request("r1", question, text("Still two failures."), monday.plusSeconds(300),
                monday.plusSeconds(310), ""));

        assertThat(readLong(upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-b.json", b, OLD),
                Sent.of(SHOP, "s-c.json", c, OLD)))), "$.added")).isEqualTo(2);
        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-a.json", a, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.alreadyThere")).isZero();
        assertThat(jdbc.sql("select count(*) from prompt_entry where prompt = ?").param(question).query(Long.class)
                .single()).isEqualTo(3);
    }

    /** A Claude Code session asking {@code prompt} at {@code at}, answered with {@code answer}, in shop-api. */
    private MvcTestResult claudeCode(String session, String prompt, String answer, Instant at) {
        java.util.function.BiFunction<String, Instant, String> line = (type, when) -> "{\"parentUuid\":null,"
                + "\"isSidechain\":false,\"userType\":\"external\",\"cwd\":\"C:\\\\work\\\\shop-api\",\"sessionId\":\""
                + session + "\",\"version\":\"2.1.0\",\"type\":\"" + type + "\",\"uuid\":\"u-" + when
                + "\",\"timestamp\":\"" + when + "\"";
        String body = String.join("\n",
                line.apply("user", at) + ",\"message\":{\"role\":\"user\",\"content\":" + quote(prompt) + "}}",
                line.apply("assistant", at.plusSeconds(5)) + ",\"message\":{\"id\":\"m\",\"role\":\"assistant\","
                        + "\"model\":\"claude-opus-5-5\",\"content\":[{\"type\":\"text\",\"text\":" + quote(answer) + "}]}}",
                line.apply("system", at.plusSeconds(6)) + ",\"subtype\":\"turn_duration\",\"durationMs\":900}");
        return mvc.post().uri("/api/import/chats").contentType(MediaType.parseMediaType("application/x-ndjson"))
                .content(body.getBytes(StandardCharsets.UTF_8)).exchange();
    }

    @Test
    void theTwoImportsNeverTakeEachOthersChats() {
        String question = "Explain why the checkout test is flaky";
        // Copilot first, then Claude Code asking the same in its own session half a minute later
        assertThat(readLong(upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-y.json", snapshot("s-y", null,
                request("r1", "yes", text("Copilot carried on."), T0, T0.plusSeconds(5), "")), OLD)))), "$.added"))
                .isEqualTo(1);
        MvcTestResult claude = claudeCode("cc-1", "yes", "Claude carried on.", T0.plusSeconds(30));
        assertThat(readLong(claude, "$.added")).isEqualTo(1);
        assertThat(readLong(claude, "$.alreadyThere")).isZero();
        // Claude Code first, three seconds into a Copilot request asking the same
        assertThat(readLong(claudeCode("cc-2", question, "Claude's answer", T0.plusSeconds(603)), "$.added"))
                .isEqualTo(1);
        MvcTestResult copilot = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-c.json", snapshot("s-c",
                null, request("r1", question, text("Copilot's own answer"), T0.plusSeconds(600), T0.plusSeconds(620),
                        "")), OLD))));
        assertThat(readLong(copilot, "$.added")).isEqualTo(1);
        assertThat(readLong(copilot, "$.alreadyThere")).isZero();
        assertThat(jdbc.sql("select source || ': ' || response from prompt_entry order by id").query(String.class)
                .list()).containsExactly("copilot-import: Copilot carried on.", "claude-code-import: Claude carried on.",
                        "claude-code-import: Claude's answer", "copilot-import: Copilot's own answer");
    }

    @Test
    void aClaudeCodeChatHoldingCopilotsTextWordForWordStaysClaudeCodesToImport() {
        // Claude Code saved it over MCP; Copilot asked and was answered the same, word for word
        String question = "Why does checkout fail on Mondays?";
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response",
                "A cold cache.", "source", "claude-code-mcp", "capturedAt", T0.plusSeconds(4)))).hasStatus(201);

        MvcTestResult copilot = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json", snapshot("s-1",
                null, request("r1", question, text("A cold cache."), T0, T0.plusSeconds(3), "")), OLD))));
        assertThat(readLong(copilot, "$.alreadyThere")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from import_match").query(Long.class).single()).isZero();

        // Claude Code's own transcript reads a little otherwise than what it passed over MCP
        MvcTestResult claude = claudeCode("cc-1", question, "A cold cache.\n\n(checked)", T0);
        assertThat(readLong(claude, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(claude, "$.added")).isZero();
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aCopilotRequestTakesAChatOfItsTextWordForWordUnlessAnotherAiToolSavedIt() {
        // saved an hour before, so only their exact text finds them
        String[] sources = {"manual", "mcp", "copilot-mcp", "claude-code-mcp", "Claude-Code-Hook"};
        String[] requests = new String[sources.length];
        for (int i = 0; i < sources.length; i++) {
            String question = "Why does checkout fail on day " + i + "?";
            assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response",
                    "Because of " + sources[i] + ".", "source", sources[i], "capturedAt", T0.minusSeconds(3600))))
                    .hasStatus(201);
            requests[i] = request("r" + i, question, text("Because of " + sources[i] + "."), T0.plusSeconds(60L * i),
                    T0.plusSeconds(60L * i + 5), "");
        }

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json",
                snapshot("s-1", null, requests), OLD))));

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(sources.length);
        assertThat(jdbc.sql("select p.source from import_match m join prompt_entry p on p.id = m.prompt_id")
                .query(String.class).list()).containsExactlyInAnyOrder("manual", "mcp", "copilot-mcp");
    }

    @Test
    void aChatAnExportSavedIsNeverTakenForACopilotRequest() {
        String question = "Explain why the checkout test is flaky";
        for (String source : List.of("chatgpt-export", "claude-export")) {
            assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response",
                    source + "'s answer", "source", source, "capturedAt", T0.plusSeconds(3)))).hasStatus(201);
        }

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-e.json", snapshot("s-e",
                null, request("r1", question, text("Copilot's own answer"), T0, T0.plusSeconds(20), "")), OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.alreadyThere")).isZero();
    }

    @Test
    void aQuestionAskedTwiceInASessionWithoutTimesIsTwoChats() {
        // no time for the turns: both take the session's creation date
        String session = "{\"version\":3,\"sessionId\":\"s-old\",\"creationDate\":" + ms(T0) + ",\"requests\":["
                + "{\"requestId\":\"r1\",\"message\":{\"text\":\"Explain this stack trace to me\"},\"response\":[{\"value\":"
                + "\"A null cart.\"}]},{\"requestId\":\"r2\",\"message\":{\"text\":\"Explain this stack trace to me\"},"
                + "\"response\":[{\"value\":\"Now a missing user.\"}]}]}";
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-old.json", session, OLD)));

        MvcTestResult first = upload(part);
        assertThat(readLong(first, "$.added")).isEqualTo(2);

        MvcTestResult again = upload(part);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
    }

    @Test
    void aShortQuestionCopilotSavedCountsAsThereButNotOneAnotherToolSaved() {
        // Copilot's own "continue", saved while it ran, worded otherwise; Claude Code's "go on" in another window
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", "continue", "response",
                "Saved by Copilot", "source", "copilot-mcp", "capturedAt", T0.plusSeconds(10)))).hasStatus(201);
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", "go on", "response",
                "Saved by Claude Code", "source", "claude-code-mcp", "capturedAt", T0.plusSeconds(65)))).hasStatus(201);
        String session = snapshot("s-short", null,
                request("r1", "continue", text("Carrying on with the cart."), T0, T0.plusSeconds(20), ""),
                request("r2", "go on", text("Going on."), T0.plusSeconds(60), T0.plusSeconds(70), ""));
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-short.json", session, OLD)));

        MvcTestResult first = upload(part);
        assertThat(readLong(first, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(first, "$.added")).isEqualTo(1);
        MvcTestResult again = upload(part);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
        assertThat(jdbc.sql("select response from prompt_entry where source = 'copilot-import'").query(String.class)
                .list()).containsExactly("Going on.");
    }

    @Test
    void aCopilotBackupSavedWithoutASourceIsAlreadyThere() {
        // backup_prompt saves "mcp" when no source is named, as Copilot's instructions asked for none before
        String question = "Why does checkout fail on an empty cart?";
        for (String[] chat : List.of(new String[] {question, "Null cart id (as Copilot passed it)."},
                new String[] {"continue", "Carrying on (as Copilot passed it)."})) {
            assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", chat[0], "response", chat[1],
                    "source", "mcp", "capturedAt", T0.plusSeconds(chat[0].equals(question) ? 3 : 63)))).hasStatus(201);
        }
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json", snapshot("s-1", null,
                request("r1", question, text("Null cart id."), T0, T0.plusSeconds(10), ""),
                request("r2", "continue", text("Carrying on."), T0.plusSeconds(60), T0.plusSeconds(70), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isZero();
    }

    @Test
    void copilotsOwnChatIsThereWhateverTheCaseOfItsSource() {
        String question = "Why does checkout fail on an empty cart?";
        for (String[] chat : List.of(new String[] {question, "Copilot-MCP", "3"}, new String[] {"continue", "MCP", "63"})) {
            assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", chat[0], "response",
                    "As Copilot passed it, saved as " + chat[1] + ".", "source", chat[1], "capturedAt",
                    T0.plusSeconds(Long.parseLong(chat[2]))))).hasStatus(201);
        }
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json", snapshot("s-1", null,
                request("r1", question, text("Null cart id."), T0, T0.plusSeconds(10), ""),
                request("r2", "continue", text("Carrying on."), T0.plusSeconds(60), T0.plusSeconds(70), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isZero();
    }

    @Test
    void anotherToolsChatOfTheSameQuestionNeverHidesCopilotsAnswer() {
        String question = "Why does checkout fail on an empty cart?";
        // asked of Claude Code side by side (over MCP, and by the old Stop hook), and added by hand, while Copilot ran
        for (String source : List.of("claude-code-mcp", "claude-code-hook", "manual")) {
            assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response",
                    source + "'s answer", "source", source, "capturedAt", T0.plusSeconds(3)))).hasStatus(201);
        }
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json", snapshot("s-1", null,
                request("r1", question, text("Copilot's answer."), T0, T0.plusSeconds(10), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.alreadyThere")).isZero();
        assertThat(jdbc.sql("select response from prompt_entry where source = 'copilot-import'").query(String.class)
                .list()).containsExactly("Copilot's answer.");
    }

    @Test
    void aShortQuestionImportedAgainWithItsAnswerWrittenOtherwiseIsStillThere() {
        upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-s.json", snapshot("s-s", null,
                request("r1", "continue", text("Carrying on."), T0, T0.plusSeconds(5), "")), OLD))));

        MvcTestResult again = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-s.json", snapshot("s-s", null,
                request("r1", "continue", text("Carrying on (rendered differently)."), T0, T0.plusSeconds(5), "")),
                OLD))));

        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(1);
        assertThat(jdbc.sql("select response from prompt_entry").query(String.class).list())
                .containsExactly("Carrying on.");
    }

    @Test
    void oneChatSavedMeanwhileStandsForOneRequestOnly() {
        String question = "Why does checkout fail on an empty cart?";
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response",
                "Saved by Copilot", "source", "copilot-mcp", "capturedAt", T0.plusSeconds(15)))).hasStatus(201);
        // two windows asked it at about the same time
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "s-1.json", snapshot("s-1", null, request("r1", question, text("Null cart id."), T0,
                        T0.plusSeconds(20), "")), OLD),
                Sent.of(SHOP, "s-2.json", snapshot("s-2", null, request("r1", question, text("An empty list."),
                        T0.plusSeconds(1), T0.plusSeconds(25), "")), OLD + 1)));

        MvcTestResult first = upload(part);
        assertThat(readLong(first, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(first, "$.added")).isEqualTo(1);

        MvcTestResult again = upload(part);
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(again, "$.added")).isZero();
    }

    private void savedByCopilot(String question, String answer, Instant at) {
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", question, "response", answer,
                "source", "copilot-mcp", "capturedAt", at))).hasStatus(201);
    }

    @Test
    void aRequestTakesTheChatSavedClosestToItsEndNotTheOldest() {
        String question = "Why does checkout fail on an empty cart?";
        savedByCopilot(question, "Saved by Copilot for window 1", T0.plusSeconds(11)); // only window 1 can take it
        savedByCopilot(question, "Saved by Copilot for window 2", T0.plusSeconds(59));
        // window 2's session comes first in the part; it ran from T0+1 to T0+60 and could take either chat
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "s-2.json", snapshot("s-2", null, request("r1", question, text("An empty list."),
                        T0.plusSeconds(1), T0.plusSeconds(60), "")), OLD),
                Sent.of(SHOP, "s-1.json", snapshot("s-1", null, request("r1", question, text("Null cart id."), T0,
                        T0.plusSeconds(10), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isZero();
    }

    @Test
    void aRequestTakesTheChatWithItsOwnAnswerFirst() {
        String question = "Why does checkout fail on an empty cart?";
        savedByCopilot(question, "Saved by Copilot for window 1", T0.plusSeconds(29)); // nearest window 2's end
        savedByCopilot(question, "An empty list.", T0.plusSeconds(50)); // window 2's answer, word for word
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "s-2.json", snapshot("s-2", null, request("r1", question, text("An empty list."),
                        T0.plusSeconds(1), T0.plusSeconds(30), "")), OLD),
                Sent.of(SHOP, "s-1.json", snapshot("s-1", null, request("r1", question, text("Null cart id."),
                        T0.plusSeconds(2), T0.plusSeconds(5), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isZero();
    }

    @Test
    void oneChatSavedMeanwhileStandsForOneRequestAcrossPartsAndImportsAgain() {
        String question = "Refactor the payment retry loop to use exponential backoff with jitter";
        savedByCopilot(question, "Saved by Copilot", T0.plusSeconds(15));
        java.util.function.Function<String, byte[]> window = id -> part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP,
                id + ".json", snapshot(id, null, request("r1", question, text(id + " answer."),
                        T0.plusSeconds(id.equals("z1") ? 0 : 1), T0.plusSeconds(id.equals("z1") ? 20 : 25), "")), OLD)));

        MvcTestResult first = upload(window.apply("z1"));
        MvcTestResult second = upload(window.apply("z2")); // a later part of the same import

        assertThat(readLong(first, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(second, "$.added")).isEqualTo(1);
        assertThat(readLong(second, "$.alreadyThere")).isZero();
        // imported again, the other way round: the same pairs
        for (String id : List.of("z2", "z1")) {
            MvcTestResult again = upload(window.apply(id));
            assertThat(readLong(again, "$.alreadyThere")).as(id).isEqualTo(1);
            assertThat(readLong(again, "$.added")).as(id).isZero();
        }
        assertThat(jdbc.sql("select coalesce(conversation_id, '-') || ' ' || source || ': ' || response "
                + "from prompt_entry order by id").query(String.class).list())
                .containsExactly("- copilot-mcp: Saved by Copilot", "z2 copilot-import: z2 answer.");
    }

    @Test
    void aShortQuestionsChatTakenOnceStaysItsChatWhenTheAnswerReadsOtherwiseLater() {
        // added by hand word for word: no AI tool's chat of Copilot's, so taken by its exact text only
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", "continue", "response",
                "Carrying on.", "capturedAt", T0.plusSeconds(3)))).hasStatus(201);
        java.util.function.Function<String, byte[]> session = answer -> part(Map.of(SHOP, SHOP_META), List.of(Sent.of(
                SHOP, "s-s.json", snapshot("s-s", null, request("r1", "continue", text(answer), T0, T0.plusSeconds(5),
                        "")), OLD)));

        MvcTestResult first = upload(session.apply("Carrying on."));
        MvcTestResult again = upload(session.apply("Carrying on, read another way.")); // as a later VS Code shows it

        assertThat(readLong(first, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void inOnePartAChatHoldingARequestsAnswerWordForWordIsThatRequestsWhateverComesFirst(boolean z2First) {
        String question = "Refactor the payment retry loop to use exponential backoff with jitter";
        savedByCopilot(question, "z2 answer.", T0.plusSeconds(15)); // in both requests' times; z2's answer
        java.util.function.Function<String, Sent> window = id -> Sent.of(SHOP, id + ".json", snapshot(id, null,
                request("r1", question, text(id + " answer."), T0.plusSeconds(id.equals("z1") ? 0 : 1),
                        T0.plusSeconds(id.equals("z1") ? 12 : 13), "")), OLD);
        List<Sent> files = z2First ? List.of(window.apply("z2"), window.apply("z1"))
                : List.of(window.apply("z1"), window.apply("z2"));

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), files));

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select coalesce(conversation_id, '-') || ' ' || source || ': ' || response "
                + "from prompt_entry order by id").query(String.class).list())
                .containsExactly("- copilot-mcp: z2 answer.", "z1 copilot-import: z1 answer.");
    }

    @Test
    void aChatAnotherSessionTookStaysFreeForItInAPartWhereAnotherRequestHoldsItsTextFirst() {
        String question = "Refactor the payment retry loop to use exponential backoff with jitter";
        savedByCopilot(question, "z2 answer.", T0.plusSeconds(15)); // in both requests' times; z2's answer
        java.util.function.Function<String, Sent> window = id -> Sent.of(SHOP, id + ".json", snapshot(id, null,
                request("r1", question, text(id + " answer."), T0.plusSeconds(id.equals("z1") ? 0 : 1),
                        T0.plusSeconds(id.equals("z1") ? 12 : 13), "")), OLD);
        // z1 alone first: the chat saved in its time stands for it; then z2, whose text that chat holds
        assertThat(readLong(upload(part(Map.of(SHOP, SHOP_META), List.of(window.apply("z1")))), "$.alreadyThere"))
                .isEqualTo(1);
        assertThat(readLong(upload(part(Map.of(SHOP, SHOP_META), List.of(window.apply("z2")))), "$.alreadyThere"))
                .isEqualTo(1);

        // both again in one part, z2 first: its text is there, but the chat stays z1's
        MvcTestResult again = upload(part(Map.of(SHOP, SHOP_META), List.of(window.apply("z2"), window.apply("z1"))));

        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(2);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select conversation_id from import_match").query(String.class).list())
                .containsExactly("z1");
    }

    @Test
    void aTakenChatDeletedIsFreeAgainAndRestoredIsPairedAgain() {
        String question = "Why does checkout fail on an empty cart?";
        savedByCopilot(question, "Saved by Copilot", T0.plusSeconds(15)); // in both sessions' times
        long id = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        byte[] s1 = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-1.json", snapshot("s-1", null,
                request("r1", question, text("Null cart id."), T0, T0.plusSeconds(20), "")), OLD)));
        byte[] s2 = part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-2.json", snapshot("s-2", null,
                request("r1", question, text("An empty list."), T0.plusSeconds(1), T0.plusSeconds(25), "")), OLD)));
        java.util.function.Supplier<List<String>> matches = () -> jdbc.sql("select p.source || ' ' || m.conversation_id "
                + "from import_match m join prompt_entry p on p.id = m.prompt_id").query(String.class).list();

        assertThat(readLong(upload(s1), "$.alreadyThere")).isEqualTo(1);
        assertThat(matches.get()).containsExactly("copilot-mcp s-1");

        // deleted, it stands for no request any more; while it is in Recently deleted s-2 saves its own answer
        assertThat(mvc.delete().uri("/api/prompts/" + id).exchange()).hasStatus(204);
        assertThat(matches.get()).isEmpty();
        assertThat(readLong(upload(s2), "$.added")).isEqualTo(1);

        // restored, s-1 imported again takes it again, and adds nothing
        long trashed = jdbc.sql("select id from deleted_chat").query(Long.class).single();
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(trashed)))).hasStatusOk();
        MvcTestResult again = upload(s1);
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(matches.get()).containsExactly("copilot-mcp s-1");
        assertThat(jdbc.sql("select coalesce(conversation_id, '-') || ' ' || source || ': ' || response "
                + "from prompt_entry order by source").query(String.class).list())
                .containsExactly("s-2 copilot-import: An empty list.", "- copilot-mcp: Saved by Copilot");
    }

    @Test
    void aChatHoldingARequestsOwnTextStandsForThatRequestOnly() {
        String question = "Refactor the payment retry loop to use exponential backoff with jitter";
        // word for word z1's request, but saved after z1's time, while z2 ran
        savedByCopilot(question, "z1 answer.", T0.plusSeconds(60));
        java.util.function.BiFunction<String, Integer, byte[]> window = (id, at) -> part(Map.of(SHOP, SHOP_META),
                List.of(Sent.of(SHOP, id + ".json", snapshot(id, null, request("r1", question, text(id + " answer."),
                        T0.plusSeconds(at), T0.plusSeconds(at + 10), "")), OLD)));

        assertThat(readLong(upload(window.apply("z1", 0)), "$.alreadyThere")).isEqualTo(1);
        MvcTestResult z2 = upload(window.apply("z2", 30));

        assertThat(readLong(z2, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void theCopyVsCodeShowsIsTheOneImported() {
        String shopAgain = "Code/User/workspaceStorage/ccc";
        String older = snapshot("s-1", null, request("r1", "first", text("One."), T0, T0.plusSeconds(1), ""));
        String newer = snapshot("s-1", null, request("r1", "first", text("One."), T0, T0.plusSeconds(1), ""),
                request("r2", "second", text("Two."), T0.plusSeconds(10), T0.plusSeconds(11), ""));
        // in one folder the .jsonl wins over the .json, even a newer .json
        String log = "{\"kind\":0,\"v\":" + snapshot("s-2", null,
                request("r1", "from the log", text("Yes."), T0, T0.plusSeconds(1), "")) + "}\n";
        String stale = snapshot("s-2", null, request("r1", "from the old snapshot", text("No."), T0, T0.plusSeconds(1), ""));
        // a damaged log gives way to the snapshot beside it
        String damaged = "{\"kind\":0,\"v\":{\"version\":3,\"requests\":[]}}\n{\"kind\":1,\n{\"kind\":1}\n";
        String fallback = snapshot("s-3", null, request("r1", "kept by the snapshot", text("Ok."), T0, T0.plusSeconds(1),
                ""));
        byte[] part = part(Map.of(SHOP, SHOP_META, shopAgain, "{\"workspace\":\"file:///c%3A/work/shop-api.code-workspace\"}"),
                List.of(Sent.of(SHOP, "s-1.json", older, OLD), Sent.of(shopAgain, "s-1.json", newer, OLD + 60_000),
                        Sent.of(SHOP, "s-2.jsonl", log, OLD), Sent.of(SHOP, "s-2.json", stale, OLD + 60_000),
                        Sent.of(SHOP, "s-3.jsonl", damaged, OLD + 60_000), Sent.of(SHOP, "s-3.json", fallback, OLD)));

        MvcTestResult result = upload(part);

        assertThat(readLong(result, "$.sessions")).isEqualTo(3);
        assertThat(readLong(result, "$.added")).isEqualTo(4);
        assertThat(readLong(result, "$.damaged")).isZero();
        assertThat(list(result, "$.problems")).containsExactly(
                "A chat session's newest file couldn't be read, so an older copy of it was imported");
        assertThat(jdbc.sql("select prompt from prompt_entry order by prompt").query(String.class).list())
                .containsExactly("first", "from the log", "kept by the snapshot", "second");
    }

    @Test
    void sessionsThatCantBeImportedAreCountedByWhy() {
        byte[] part = part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "newer.json", "{\"version\":9,\"requests\":[]}", OLD),
                Sent.of(SHOP, "other.jsonl", "{\"kind\":0,\"v\":{\"requests\":[]}}\n{\"kind\":5}\n", OLD),
                Sent.of(SHOP, "damaged.json", "{\"version\":3,\"requests\":[{]},\"more\":true}", OLD),
                Sent.of(SHOP, "nothing.jsonl", "", OLD),
                Sent.of(SHOP, "no-turns.json", snapshot("no-turns", null), OLD),
                Sent.left(SHOP, "busy.jsonl", 10, "unreadable"),
                Sent.of(SHOP, "fine.json", snapshot("fine", null, request("r1", "hi", text("Hello."), T0,
                        T0.plusSeconds(1), "")), OLD)));

        MvcTestResult result = upload(part);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.sessions")).isEqualTo(7);
        assertThat(readLong(result, "$.unknownFormat")).isEqualTo(2);
        assertThat(readLong(result, "$.damaged")).isEqualTo(1);
        assertThat(readLong(result, "$.empty")).isEqualTo(2);
        assertThat(readLong(result, "$.tooLarge")).isZero();
        assertThat(list(result, "$.problems")).contains(
                "busy.jsonl couldn't be read: VS Code may have been writing it. Import again");
        assertThat(readLong(result, "$.unreadable")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
    }

    @Test
    void aRequestStillBeingAnsweredWaitsWhileVsCodeIsWritingTheFile() {
        String session = snapshot("s-run", null,
                request("r1", "done", text("Yes."), T0, T0.plusSeconds(1), ""),
                request("r2", "running", text("Partly"), T0.plusSeconds(5), T0.plusSeconds(6), "")
                        .replace("\"value\":1,\"completedAt\":" + ms(T0.plusSeconds(6)), "\"value\":0"));

        MvcTestResult fresh = upload(part(Map.of(), List.of(Sent.of(null, "s-run.json", session,
                Instant.now().toEpochMilli()))));
        assertThat(readLong(fresh, "$.added")).isEqualTo(1);
        assertThat(readLong(fresh, "$.inProgress")).isEqualTo(1);

        MvcTestResult later = upload(part(Map.of(), List.of(Sent.of(null, "s-run.json", session, OLD))));
        assertThat(readLong(later, "$.added")).isEqualTo(1);
        assertThat(readLong(later, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(later, "$.inProgress")).isZero();
        assertThat(jdbc.sql("select response from prompt_entry where prompt = 'running'").query(String.class).single())
                .isEqualTo("Partly");
    }

    @Test
    void aRequestWaitingForInputWaitsHoweverOldTheFile() {
        String session = snapshot("s-ask", null,
                request("r1", "done", text("Yes."), T0, T0.plusSeconds(1), ""),
                request("r2", "may I run the tests?", text("Waiting for your answer"), T0.plusSeconds(5),
                        T0.plusSeconds(6), "").replace("\"value\":1,", "\"value\":4,"));

        MvcTestResult result = upload(part(Map.of(), List.of(Sent.of(null, "s-ask.json", session, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.inProgress")).isEqualTo(1);
        assertThat(readLong(result, "$.chats")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from prompt_entry where prompt = 'may I run the tests?'")
                .query(Long.class).single()).isZero();
    }

    @Test
    void theAgentsWindowsChatsGoToTheirOwnFolders() {
        String agents = "Code/User/workspaceStorage/ddd";
        String session = snapshot("s-agent", null, request("r1", "tidy up", text("Done."), T0, T0.plusSeconds(1), ""))
                .replace("\"requests\"", "\"workingDirectory\":\"file:///c%3A/work/notes\",\"requests\"");

        MvcTestResult result = upload(part(Map.of(agents, "{\"workspace\":\"file:///c%3A/Users/someone/AppData/"
                + "Roaming/Code/User/agent-sessions.code-workspace\"}"), List.of(Sent.of(agents, "s-agent.json",
                session, OLD))));

        assertThat(list(result, "$.workspaces")).containsExactly("notes");
    }

    @Test
    void theFoldersSayWhichOnesVsCodeNoLongerShows() {
        List<Map<String, Object>> folders = List.of(
                folder("ws/no-meta", null, null, false),
                folder("ws/shop-old", "{\"folder\":\"file:///c%3A/work/shop\"}", OLD, false),
                folder("ws/shop-new", "{\"folder\":\"file:///C%3A/Work/Shop\"}", OLD + 1000, false),
                folder("ws/deleted", "{\"workspace\":\"file:///c%3A/Users/someone/AppData/Roaming/Code/Workspaces/1/"
                        + "workspace.json\"}", OLD, true),
                folder("ws/blog", BLOG_META, OLD, false),
                folder("ws/agents", "{\"workspace\":\"file:///c%3A/x/agent-sessions.code-workspace\"}", OLD, false));

        MvcTestResult result = postJson("/api/import/copilot/folders", Map.of("folders", folders));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.count")).isEqualTo(6);
        assertThat(readLong(result, "$.notShown")).isEqualTo(3);
        assertThat((String) read(result, "$.noFolderWorkspace")).isEqualTo("GitHub Copilot (no folder)");
        List<Map<String, Object>> listed = list(result, "$.folders");
        assertThat(listed).extracting(f -> f.get("key"), f -> f.get("workspace"), f -> f.get("shown")).containsExactly(
                tuple("ws/no-meta", "GitHub Copilot (no folder)", false),
                tuple("ws/shop-old", "shop", false),
                tuple("ws/shop-new", "Shop", true),
                tuple("ws/deleted", "Untitled workspace", false),
                tuple("ws/blog", "blog", true),
                tuple("ws/agents", null, true));
    }

    private static Map<String, Object> folder(String key, String meta, Long modified, boolean obsolete) {
        Map<String, Object> folder = new LinkedHashMap<>();
        folder.put("key", key);
        folder.put("meta", meta);
        folder.put("modified", modified);
        folder.put("obsolete", obsolete);
        return folder;
    }

    @Test
    void anUploadThatIsntAPartOfTheImportIsRefusedAndSavesNothing() {
        String fine = snapshot("fine", null, request("r1", "hi", text("Hello."), T0, T0.plusSeconds(1), ""));
        assertThat(upload("no line break, no list".getBytes(StandardCharsets.UTF_8))).hasStatus(400);
        assertThat(upload("[1,2]\n".getBytes(StandardCharsets.UTF_8))).hasStatus(400);
        assertThat(upload(part(Map.of(), List.of(Sent.left(null, "x.json", 10, "because"))))).hasStatus(400);
        byte[] whole = part(Map.of(), List.of(Sent.of(null, "fine.json", fine, OLD)));
        MvcTestResult shortened = upload(Arrays.copyOf(whole, whole.length - 5));
        assertThat(shortened).hasStatus(400);
        assertThat((String) read(shortened, "$.detail")).contains("ended before all the chat files arrived");
        MvcTestResult longer = upload(Arrays.copyOf(whole, whole.length + 3));
        assertThat(longer).hasStatus(400);
        assertThat((String) read(longer, "$.detail")).contains("holds more than the chat files it lists");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
    }

    /** The first line of a part alone, listing {@code files}. */
    private byte[] manifest(List<Map<String, Object>> files) {
        return (json.writeValueAsString(Map.of("folders", Map.of(), "files", files)) + "\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> listed(String name, long size, String skip) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("folder", null);
        entry.put("name", name);
        entry.put("size", size);
        entry.put("modified", OLD);
        entry.put("transferred", false);
        entry.put("skip", skip);
        return entry;
    }

    @Test
    void aPartsLimitsAreCheckedBeforeAnyFileIsRead() {
        long most = CopilotImportService.MOST_BYTES;
        assertThat(upload(manifest(List.of(listed(null, 10, null))))).hasStatus(400);
        assertThat(upload(manifest(List.of(listed("", 10, null))))).hasStatus(400);
        assertThat(upload(manifest(List.of(listed("big.json", most + 1, null))))).hasStatus(400);
        assertThat(upload(manifest(List.of(listed("a.json", Long.MAX_VALUE, null),
                listed("b.json", Long.MAX_VALUE, null))))).hasStatus(400);
        assertThat(upload(manifest(List.of(listed("big.json", 10, "too-large"))))).hasStatus(400);
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i <= CopilotImportService.MOST_FILES; i++) {
            many.add(listed("s-" + i + ".json", 10, "unreadable"));
        }
        assertThat(upload(manifest(many))).hasStatus(400);
        byte[] endless = ("[" + " ".repeat(CopilotImportService.MANIFEST_MOST) + "]\n").getBytes(StandardCharsets.UTF_8);
        assertThat(upload(endless)).hasStatus(400);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
    }

    @Test
    void aFileNotNamedLikeASessionIsCountedAndTheOthersGoOn() {
        String fine = snapshot("fine", null, request("r1", "hi", text("Hello."), T0, T0.plusSeconds(1), ""));
        MvcTestResult result = upload(part(Map.of(), List.of(Sent.of(null, "../state.vscdb", fine, OLD),
                Sent.of(null, "notes.txt", fine, OLD), Sent.of(null, "a:b.json", fine, OLD),
                Sent.of(null, "x".repeat(251) + ".json", fine, OLD), Sent.of(null, "fine.json", fine, OLD))));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.sessions")).isEqualTo(5);
        assertThat(readLong(result, "$.unknownFormat")).isEqualTo(4);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(list(result, "$.problems")).containsExactly(
                "A file that isn't one of VS Code's chat sessions (by its name) was left out");
    }

    /** The copies this instance holds now. */
    private Set<Path> temporaryFiles() throws IOException {
        Path folder = getBean(CopilotImportService.class).tempCopies.folder();
        if (folder == null) {
            return Set.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(f -> !f.getFileName().toString().equals(TempCopies.LOCK)).collect(Collectors.toSet());
        }
    }

    /** Whether there is a temporary copy that was not there {@code before}. */
    private boolean holdsMoreThan(Set<Path> before) {
        try {
            return !before.containsAll(temporaryFiles());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void noTemporaryFileIsLeftBehindWhateverHappens() throws IOException {
        Set<Path> before = temporaryFiles();
        String one = snapshot("s-1", null, request("r1", "first", text("One."), T0, T0.plusSeconds(1), ""));
        String two = snapshot("s-2", null, request("r1", "second", text("Two."), T0, T0.plusSeconds(1), ""));
        byte[] whole = part(Map.of(), List.of(Sent.of(null, "s-1.json", one, OLD), Sent.of(null, "s-2.json", two, OLD)));

        assertThat(upload(whole)).hasStatusOk();
        assertThat(upload(Arrays.copyOf(whole, whole.length - 5))).hasStatus(400); // the second file cut off
        assertThat(upload(Arrays.copyOf(whole, whole.length + 5))).hasStatus(400); // more than listed

        assertThat(temporaryFiles()).isSubsetOf(before);
    }

    // ---------------------------------------------------------------- large and interrupted imports (PBACKUP-20, 25)

    @Test
    void aSessionOverTheOldHundredMegabyteLimitImportsWithoutItsToolOutput() {
        String output = "x".repeat(101 * 1024 * 1024);
        String session = snapshot("big", null, request("r1", "read it all", text("Read.") + ","
                + "{\"kind\":\"toolInvocationSerialized\",\"resultDetails\":{\"output\":\"" + output + "\"}}", T0,
                T0.plusSeconds(1), ""));

        MvcTestResult result = upload(part(Map.of(), List.of(Sent.of(null, "big.json", session, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(jdbc.sql("select response from prompt_entry").query(String.class).single()).isEqualTo("Read.");
    }

    @Test
    void anUploadFromAnotherPageIsRefusedAndNothingIsSavedOrLeft() throws IOException {
        Set<Path> before = temporaryFiles();
        String one = snapshot("s-1", null, request("r1", "first", text("One."), T0, T0.plusSeconds(1), ""));

        MvcTestResult result = mvc.post().uri("/api/import/copilot").header("Origin", "https://evil.example")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(part(Map.of(), List.of(Sent.of(null, "s-1.json", one, OLD)))).exchange();

        assertThat(result).hasStatus(403);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        assertThat(temporaryFiles()).isSubsetOf(before);
    }

    @Test
    void anImportStoppedPartwayFinishesWhenRunAgainAndAddsNothingTwice() {
        String first = request("r1", "first", text("One."), T0, T0.plusSeconds(1), "");
        String second = request("r2", "second", text("Two."), T0.plusSeconds(60), T0.plusSeconds(61), "");
        String whole = snapshot("s-1", null, first, second);
        // VS Code's file as it was copied while being written, then whole
        String cut = whole.substring(0, whole.indexOf("\"requestId\":\"r2\"") + 30);

        MvcTestResult partway = upload(part(Map.of(), List.of(Sent.of(null, "s-1.json", cut, OLD))));
        assertThat(readLong(partway, "$.added")).isEqualTo(1);
        assertThat(readLong(partway, "$.cutShort")).isEqualTo(1);
        assertThat(list(partway, "$.cutShortFiles")).containsExactly("s-1.json");
        assertThat(list(partway, "$.problems")).isEmpty();

        MvcTestResult again = upload(part(Map.of(), List.of(Sent.of(null, "s-1.json", whole, OLD))));
        assertThat(readLong(again, "$.added")).isEqualTo(1);
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void cutFilesAreNamedApartAndNeverCrowdOutWhatElseWentWrong() {
        List<Sent> files = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            String whole = snapshot("s-" + i, null, request("a" + i, "first " + i, text("One."), T0,
                    T0.plusSeconds(1), ""), request("b" + i, "second " + i, text("Two."), T0.plusSeconds(60),
                    T0.plusSeconds(61), ""));
            files.add(Sent.of(null, "s-" + i + ".json", whole.substring(0, whole.indexOf("\"requestId\":\"b") + 30),
                    OLD));
        }
        // cut inside its first request: nothing to import, and said
        String none = snapshot("s-9", null, request("a9", "only", text("One."), T0, T0.plusSeconds(1), ""));
        files.add(Sent.of(null, "s-9.json", none.substring(0, none.indexOf("\"requestId\"") + 30), OLD));

        MvcTestResult result = upload(part(Map.of(), files));

        assertThat(readLong(result, "$.cutShort")).isEqualTo(7);
        assertThat(list(result, "$.cutShortFiles")).containsExactly("s-1.json", "s-2.json", "s-3.json", "s-4.json",
                "s-5.json");
        assertThat(list(result, "$.problems"))
                .containsExactly("s-9.json wasn't imported: cut short: VS Code was still writing it");
    }

    // ---------------------------------------------------------------- a cut copy and the other copies of its session

    /** Request {@code n}, asked {@code n} minutes after the start. */
    private static String turn(int n) {
        return request("r" + n, "question " + n, text("Answer " + n + "."), T0.plusSeconds(60L * n),
                T0.plusSeconds(60L * n + 5), "");
    }

    /** The file as VS Code left it partway through writing request {@code n}. */
    private static String cutInside(String file, int n) {
        return file.substring(0, file.indexOf("\"requestId\":\"r" + n + "\"") + 30);
    }

    private List<String> saved() {
        return jdbc.sql("select prompt || ' / ' || response from prompt_entry order by created_at")
                .query(String.class).list();
    }

    @Test
    void aCutCopyNeverHidesTheRequestsOfAnOlderWholeOne() {
        String older = snapshot("s-1", "The whole one", turn(1), turn(2), turn(3));
        String newer = cutInside(snapshot("s-1", null, turn(1), turn(2)), 2);

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META, BLOG, SHOP_META), List.of(
                Sent.of(SHOP, "s-1.json", newer, OLD + 60_000), Sent.of(BLOG, "s-1.json", older, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(3);
        assertThat(readLong(result, "$.cutShort")).isEqualTo(1);
        assertThat(saved()).containsExactly("question 1 / Answer 1.", "question 2 / Answer 2.",
                "question 3 / Answer 3.");
        assertThat(jdbc.sql("select distinct conversation_title from prompt_entry").query(String.class).single())
                .isEqualTo("The whole one");
    }

    @Test
    void aLogCutInsideItsFirstRequestGivesWayToTheWholeSnapshot() {
        String log = "{\"kind\":0,\"v\":" + snapshot("s-1", null, turn(1), turn(2)) + "}\n";

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "s-1.jsonl", cutInside(log, 1), OLD + 60_000),
                Sent.of(SHOP, "s-1.json", snapshot("s-1", null, turn(1), turn(2)), OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.damaged")).isZero();
    }

    @Test
    void cutCopiesAndTheWholeOneAreMergedByRequestPreferringTheFinishedOneInTimeOrder() {
        // the newer log's first line holds requests 1, 2 (still running there) and 4, then is cut
        String running = turn(2).replace("\"value\":1,", "\"value\":0,").replace("Answer 2.", "Ans");
        String log = "{\"kind\":0,\"v\":" + snapshot("s-1", null, turn(1), running, turn(4), turn(5)) + "}\n";

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(
                Sent.of(SHOP, "s-1.jsonl", cutInside(log, 5), OLD + 60_000),
                Sent.of(SHOP, "s-1.json", snapshot("s-1", null, turn(1), turn(2), turn(3)), OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(4);
        assertThat(saved()).containsExactly("question 1 / Answer 1.", "question 2 / Answer 2.",
                "question 3 / Answer 3.", "question 4 / Answer 4.");
    }

    @Test
    void withNoWholeCopyTheCutOnesAreUsed() {
        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META, BLOG, SHOP_META), List.of(
                Sent.of(SHOP, "s-1.json", cutInside(snapshot("s-1", null, turn(1), turn(2)), 2), OLD + 60_000),
                Sent.of(BLOG, "s-1.json", cutInside(snapshot("s-1", null, turn(3), turn(4)), 4), OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(saved()).containsExactly("question 1 / Answer 1.", "question 3 / Answer 3.");
    }

    @Test
    void aSnapshotCutBeforeItsFirstWholeRequestIsDamagedAndSaidToBeCutShort() {
        MvcTestResult result = upload(part(Map.of(), List.of(
                Sent.of(null, "s-1.json", cutInside(snapshot("s-1", null, turn(1)), 1), OLD))));

        assertThat(readLong(result, "$.damaged")).isEqualTo(1);
        assertThat(readLong(result, "$.empty")).isZero();
        assertThat(list(result, "$.problems"))
                .containsExactly("s-1.json wasn't imported: cut short: VS Code was still writing it");
    }

    // ---------------------------------------------------------------- a half answer, completed later

    /** A log copied while VS Code was writing the answer: {@code half} is in a whole line, the rest was being written. */
    private static String halfWritten(String half) {
        String sent = request("r1", "explain the build", half.isEmpty() ? "" : text(half), T0, T0.plusSeconds(1), "")
                .replace("\"value\":1,", "\"value\":0,");
        return "{\"kind\":0,\"v\":" + snapshot("s-1", null) + "}\n{\"kind\":2,\"k\":[\"requests\"],\"v\":[" + sent
                + "]}\n{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[{\"value\":\"and the res";
    }

    private MvcTestResult uploadOne(String name, String file) {
        return upload(part(Map.of(), List.of(Sent.of(null, name, file, OLD))));
    }

    private static String finished(String... answer) {
        String parts = Arrays.stream(answer).map(CopilotImportApiTest::text).collect(Collectors.joining(","));
        return snapshot("s-1", null, request("r1", "explain the build", parts, T0, T0.plusSeconds(30), ""));
    }

    private String answer() {
        return jdbc.sql("select response from prompt_entry").query(String.class).single();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Maven compiles first.", ""})
    void aHalfAnswerIsCompletedByALaterImportOfTheWholeFile(String half) {
        assertThat(readLong(uploadOne("s-1.jsonl", halfWritten(half)), "$.added")).isEqualTo(1);
        assertThat(answer()).isEqualTo(half);

        MvcTestResult later = uploadOne("s-1.json", finished("Maven compiles first.", " Then it tests."));

        assertThat(readLong(later, "$.added")).isZero();
        assertThat(readLong(later, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(later, "$.completed")).isEqualTo(1);
        assertThat(answer()).isEqualTo("Maven compiles first. Then it tests.");
        assertThat(readLong(uploadOne("s-1.json", finished("Maven compiles first.", " Then it tests.")), "$.completed"))
                .isZero();
    }

    @Test
    void anEditedHalfAnswerIsLeftAsThePersonHasIt() {
        uploadOne("s-1.jsonl", halfWritten("Maven compiles first."));
        long id = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        assertThat(putJson("/api/prompts/" + id, Map.of("model", "my own note"))).hasStatusOk();

        MvcTestResult later = uploadOne("s-1.json", finished("Maven compiles first.", " Then it tests."));

        assertThat(readLong(later, "$.completed")).isZero();
        assertThat(readLong(later, "$.alreadyThere")).isEqualTo(1);
        assertThat(answer()).isEqualTo("Maven compiles first.");
    }

    @Test
    void onlyAFinishedAnswerThatGoesOnFromTheStoredOneCompletesIt() {
        uploadOne("s-1.jsonl", halfWritten("Maven compiles first."));

        // another answer altogether, then a longer one still being written
        assertThat(readLong(uploadOne("s-1.json", finished("Gradle, actually.")), "$.completed")).isZero();
        String running = finished("Maven compiles first.", " Then").replace("\"value\":1,", "\"value\":0,");
        assertThat(readLong(uploadOne("s-1.json", running), "$.completed")).isZero();

        assertThat(jdbc.sql("select response from prompt_entry where source = 'copilot-import' order by id limit 1")
                .query(String.class).single()).isEqualTo("Maven compiles first.");
    }

    @Test
    void aChatAnAiToolSavedIsNeverRewritten() {
        assertThat(postJson("/api/prompts", Map.of("workspace", "GitHub Copilot (no folder)", "prompt",
                "explain the build", "response", "Maven compiles first.", "source", "copilot-mcp", "capturedAt",
                T0.plusSeconds(10)))).hasStatus(201);

        MvcTestResult result = uploadOne("s-1.json", finished("Maven compiles first.", " Then it tests."));

        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(1);
        assertThat(readLong(result, "$.completed")).isZero();
        assertThat(answer()).isEqualTo("Maven compiles first.");
    }

    @Test
    void aFullDriveIsSaidBeforeAnyFileIsCopiedAndNothingIsSaved() throws IOException {
        CopilotImportService service = getBean(CopilotImportService.class);
        var free = service.freeSpace;
        Set<Path> before = temporaryFiles();
        String one = snapshot("s-1", null, request("r1", "first", text("One."), T0, T0.plusSeconds(1), ""));
        try {
            service.freeSpace = () -> 100L * 1024 * 1024;

            MvcTestResult result = upload(part(Map.of(), List.of(Sent.of(null, "s-1.json", one, OLD))));

            assertThat(result).hasStatus(507);
            // what it takes and what there is: "free about 257 MB" read as that much on top of what is free
            assertThat((String) read(result, "$.detail")).startsWith("There isn't enough free space to read these "
                    + "chats: PromptBackup needs 257 MB free on the drive of its temporary folder (")
                    .endsWith("), for a copy of the chat files while it reads them and 256 MB to spare, and only "
                            + "100 MB is free. Free some space on that drive, then import again.");
            assertThat(temporaryFiles()).isSubsetOf(before);
        } finally {
            service.freeSpace = free;
        }
    }

    @Test
    void aDriveThatFillsWhileACopyIsWrittenIsSaidAndNoCopyIsLeft() throws IOException {
        CopilotImportService service = getBean(CopilotImportService.class);
        var free = service.freeSpace;
        Set<Path> before = temporaryFiles();
        String big = snapshot("s-1", null, request("r1", "first", text("x".repeat(9 * 1024 * 1024)), T0,
                T0.plusSeconds(1), ""));
        AtomicInteger asked = new AtomicInteger();
        try {
            // room when the part arrives, none once its copy is under way, and room again once the copy is gone
            service.freeSpace = () -> {
                if (asked.getAndIncrement() == 0) {
                    return Long.MAX_VALUE;
                }
                return holdsMoreThan(before) ? 1024L : 200L * 1024 * 1024;
            };

            MvcTestResult result = upload(part(Map.of(), List.of(Sent.of(null, "s-1.json", big, OLD))));

            assertThat(result).hasStatus(507);
            assertThat((String) read(result, "$.detail")).contains("needs 266 MB free", "only 200 MB is free");
            assertThat(temporaryFiles()).isSubsetOf(before);
            assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        } finally {
            service.freeSpace = free;
        }
    }

    @Test
    void aChatWithANullCharacterIsSkippedAndTheRestOfTheSessionSaved() {
        String session = snapshot("s-nul", null,
                request("r1", "Why does NUL break the parser?", text("Odd bytes."), T0, T0.plusSeconds(5), ""),
                request("r2", "And the next one?", text("Fine."), T0.plusSeconds(10), T0.plusSeconds(15), ""))
                .replace("Why does NUL", "Why does \\u0000");

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-nul.json", session, OLD))));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.chats")).isEqualTo(2);
        assertThat(readLong(result, "$.skipped")).isEqualTo(1);
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(list(result, "$.problems")).containsExactly(
                "A chat holds a null character (U+0000), which PromptBackup can't save, so it was skipped");
        // named after the first message that could be saved
        assertThat(jdbc.sql("select prompt, conversation_title from prompt_entry").query().listOfRows())
                .containsExactly(Map.of("prompt", "And the next one?", "conversation_title", "And the next one?"));
    }

    @Test
    void aNullCharacterInTheSessionIdOrItsFolderLeavesThatOutAndSavesTheChats() {
        String session = snapshot("s-\\u0000x", null,
                request("r1", "Why does checkout fail on empty?", text("A."), T0, T0.plusSeconds(5), ""));
        String odd = "Code/User/workspaceStorage/odd";

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META, odd, "{\"folder\":\"file:///c%3A/work/shop%00api\"}"),
                List.of(Sent.of(SHOP, "s-nul.json", session, OLD), Sent.of(odd, "s-odd.json", snapshot("s-odd", null,
                        request("r1", "Why is the folder odd?", text("B."), T0, T0.plusSeconds(5), "")), OLD))));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.damaged")).isZero();
        assertThat(readLong(result, "$.skipped")).isZero();
        assertThat(jdbc.sql("select p.conversation_id || ' in ' || w.name || ' at ' || coalesce(w.path, '-') "
                + "from prompt_entry p join workspace w on w.id = p.workspace_id order by p.conversation_id")
                .query(String.class).list()).containsExactly("s-nul in shop-api at C:\\work\\shop-api",
                        "s-odd in " + CopilotImportService.NO_FOLDER + " at -");
    }

    @Test
    void aNullCharacterInTheTitleOnlyLeavesOutTheTitle() {
        String session = snapshot("s-title", "Login TITLE bug",
                request("r1", "Why does login fail?", text("A."), T0, T0.plusSeconds(5), ""),
                request("r2", "And the redirect?", text("B."), T0.plusSeconds(10), T0.plusSeconds(15), ""))
                .replace("Login TITLE bug", "Login \\u0000 bug");

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-title.json", session,
                OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.skipped")).isZero();
        assertThat(jdbc.sql("select distinct conversation_title from prompt_entry").query(String.class).list())
                .containsExactly("Why does login fail?");
    }

    @Test
    void aSessionImportedBeforeKeepsItsWorkspaceWhenItsFileMoves() {
        String r1 = request("r1", "Why does checkout fail?", text("Null cart."), T0, T0.plusSeconds(20), "");
        assertThat(readLong(upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-moved.json",
                snapshot("s-moved", "Checkout", r1), OLD)))), "$.added")).isEqualTo(1);
        // VS Code moved the chat to a window without a folder, and it went on there
        String later = snapshot("s-moved", "Checkout", r1, request("r2", "Add a test for the empty cart",
                text("Added."), T0.plusSeconds(60), T0.plusSeconds(70), ""));

        MvcTestResult again = upload(part(Map.of(), List.of(Sent.of(null, "s-moved.json", later, OLD + 60_000))));

        assertThat(readLong(again, "$.added")).isEqualTo(1);
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(1);
        assertThat(list(again, "$.workspaces")).containsExactly("shop-api");
        assertThat(jdbc.sql("select distinct w.name from prompt_entry p join workspace w on w.id = p.workspace_id")
                .query(String.class).list()).containsExactly("shop-api");
    }

    @Test
    void aRequestVsCodeSentItselfIsKeptAndMarked() {
        String session = snapshot("s-sys", null,
                request("r1", "Summarize the changes on this branch", text("Three files changed."), T0,
                        T0.plusSeconds(5), "\"isSystemInitiated\":true"),
                request("r2", "Fix the failing test please", text("Fixed."), T0.plusSeconds(10), T0.plusSeconds(15), ""),
                request("r3", "Continue the work from the plan", text("Carried on."), T0.plusSeconds(20),
                        T0.plusSeconds(25), "\"requestHiddenFromTranscript\":true"));

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-sys.json", session, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(3);
        assertThat(jdbc.sql("select prompt from prompt_entry where ? = any(tags) order by created_at")
                .param(CopilotImportService.NOT_TYPED).query(String.class).list())
                .containsExactly("Summarize the changes on this branch", "Continue the work from the plan");
        // with no title of its own, the session is named after the first thing the person typed
        assertThat(jdbc.sql("select distinct conversation_title from prompt_entry").query(String.class).list())
                .containsExactly("Fix the failing test please");
    }

    @Test
    void aChatVsCodeShortenedIsSavedAndCounted() {
        String answer = "The build log: [VS Code: value truncated for persistence; original 2000000 chars]";
        String session = snapshot("s-cut", null,
                request("r1", "Show me the whole build log", text(answer), T0, T0.plusSeconds(5), ""));

        MvcTestResult result = upload(part(Map.of(SHOP, SHOP_META), List.of(Sent.of(SHOP, "s-cut.json", session, OLD))));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.truncated")).isEqualTo(1);
        assertThat(jdbc.sql("select response from prompt_entry").query(String.class).single()).isEqualTo(answer);
    }

    @Test
    void inTheWindowsWithoutAFolderTheNewestCopyIsImported() {
        String older = "{\"kind\":0,\"v\":" + snapshot("s-x", null,
                request("r1", "from the older copy", text("Old."), T0, T0.plusSeconds(1), "")) + "}\n";
        String newer = snapshot("s-x", null, request("r1", "from the newer copy", text("New."), T0, T0.plusSeconds(1), ""));

        upload(part(Map.of(), List.of(Sent.of(null, "s-x.jsonl", older, OLD), Sent.of(null, "s-x.json", newer,
                OLD + 60_000))));

        assertThat(jdbc.sql("select prompt from prompt_entry").query(String.class).list())
                .containsExactly("from the newer copy");
    }
}
