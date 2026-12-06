package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Reading one Claude Code session file (a .jsonl transcript) into the exchanges a person had with Claude. */
class ClaudeCodeSessionTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CWD = "C:\\work\\shop-api";
    private static final String MODEL = "claude-opus-5-5";
    /** Long after every line below, so no turn counts as still running. */
    private static final Instant LATER = Instant.parse("2026-06-01T00:00:00Z");

    private static int seconds;

    /** Each line one second after the one before, from 2026-03-01 09:00 UTC. */
    private static String next() {
        return Instant.parse("2026-03-01T09:00:00Z").plusSeconds(seconds++).toString();
    }

    private static Map<String, Object> line(String type) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("parentUuid", null);
        m.put("isSidechain", false);
        m.put("userType", "external");
        m.put("cwd", CWD);
        m.put("sessionId", "s-1");
        m.put("version", "2.1.0");
        m.put("type", type);
        m.put("uuid", "u-" + seconds);
        m.put("timestamp", next());
        return m;
    }

    private static String json(Map<String, Object> m) {
        return JSON.writeValueAsString(m);
    }

    private static String user(Object content, Map<String, Object> extra) {
        Map<String, Object> m = line("user");
        m.putAll(extra);
        m.put("message", Map.of("role", "user", "content", content));
        return json(m);
    }

    private static String prompt(Object content) {
        return user(content, Map.of());
    }

    private static String assistant(String model, Map<String, Object> block, Map<String, Object> extra) {
        Map<String, Object> m = line("assistant");
        m.putAll(extra);
        m.put("message", Map.of("id", "msg-" + seconds, "role", "assistant", "model", model, "content", List.of(block)));
        return json(m);
    }

    private static String text(String text) {
        return assistant(MODEL, Map.of("type", "text", "text", text), Map.of());
    }

    private static String thinking() {
        return assistant(MODEL, Map.of("type", "thinking", "thinking", "Let me think.", "signature", "x"), Map.of());
    }

    private static String toolUse(String id, String name) {
        return assistant(MODEL, Map.of("type", "tool_use", "id", id, "name", name, "input", Map.of()), Map.of());
    }

    /** A backup_prompt call that saved this prompt (as the AI tool passed it). */
    private static String backupCall(String id, String prompt) {
        return assistant(MODEL, Map.of("type", "tool_use", "id", id, "name", "mcp__prompt-backup__backup_prompt",
                "input", Map.of("workspace", "shop-api", "prompt", prompt, "response", "…")), Map.of());
    }

    private static String toolResult(String id, boolean error) {
        return user(List.of(Map.of("type", "tool_result", "tool_use_id", id, "content", "done", "is_error", error)),
                Map.of("toolUseResult", "done"));
    }

    private static String turnEnd() {
        Map<String, Object> m = line("system");
        m.put("subtype", "turn_duration");
        m.put("durationMs", 1200);
        return json(m);
    }

    /** A line naming the session: "ai-title" (Claude's name for it) or "custom-title" (the name its user gave). */
    private static String titleLine(String type, String field, String title) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put(field, title);
        m.put("sessionId", "s-1");
        return json(m);
    }

    private static ClaudeCodeSession.Contents read(Instant now, String... lines) throws IOException {
        return ClaudeCodeSession.read(new BufferedReader(new StringReader(String.join("\n", lines))), now);
    }

    private static List<String> prompts(ClaudeCodeSession.Contents contents) {
        return contents.exchanges().stream().map(e -> e.chat().prompt()).toList();
    }

    @Test
    void aSessionIsNamedByItsTitleLinesTheNameItsUserGaveFirst() throws IOException {
        var named = read(LATER, titleLine("ai-title", "aiTitle", "Parser fix"), prompt("Fix the parser"),
                text("Fixed."), turnEnd(), titleLine("custom-title", "customTitle", "CSV parser"),
                titleLine("ai-title", "aiTitle", "Parser fix, again"));
        assertThat(named.exchanges()).extracting(e -> e.chat().title()).containsExactly("CSV parser");

        var latest = read(LATER, titleLine("ai-title", "aiTitle", "First name"), prompt("Fix the parser"),
                text("Fixed."), turnEnd(), titleLine("ai-title", "aiTitle", "  Second name  "));
        assertThat(latest.exchanges()).extracting(e -> e.chat().title()).containsExactly("Second name");

        var unnamed = read(LATER, prompt("Fix the parser"), text("Fixed."), turnEnd(),
                titleLine("custom-title", "customTitle", "   "));
        assertThat(unnamed.exchanges()).extracting(e -> e.chat().title()).containsOnlyNulls();
    }

    @Test
    void recognisesASessionFileFromItsFirstLine() {
        assertThat(ClaudeCodeSession.looksLike(prompt("Hello"))).isTrue();
        assertThat(ClaudeCodeSession.looksLike("{\"type\":\"summary\",\"summary\":\"Kafka\",\"leafUuid\":\"u-9\"}"))
                .isTrue();
        assertThat(ClaudeCodeSession.looksLike(
                "{\"type\":\"file-history-snapshot\",\"messageId\":\"m-1\",\"snapshot\":{}}")).isTrue();
        assertThat(ClaudeCodeSession.looksLike("{\"type\":\"mode\",\"mode\":\"normal\",\"sessionId\":\"s-1\"}"))
                .isTrue();

        assertThat(ClaudeCodeSession.looksLike("{")).isFalse();
        assertThat(ClaudeCodeSession.looksLike("[{\"mapping\": {}}]")).isFalse();
        assertThat(ClaudeCodeSession.looksLike("{\"title\": \"Budget\", \"mapping\": {}, \"type\": \"x\", \"id\": 1}"))
                .isFalse();
        assertThat(ClaudeCodeSession.looksLike("{\"uuid\": \"k1\", \"chat_messages\": [], \"type\": \"chat\"}"))
                .isFalse();
        assertThat(ClaudeCodeSession.looksLike("{\"display\":\"fix it\",\"timestamp\":1,\"project\":\"C:\\\\w\"}"))
                .as("the prompt history file .claude/history.jsonl is not a session").isFalse();
        assertThat(ClaudeCodeSession.looksLike("not json")).isFalse();
        assertThat(ClaudeCodeSession.looksLike(null)).isFalse();
    }

    @Test
    void pairsEachTypedMessageWithEverythingClaudeWroteBack() throws IOException {
        String firstAt;
        List<String> lines = new ArrayList<>();
        lines.add("{\"type\":\"file-history-snapshot\",\"messageId\":\"m-0\",\"snapshot\":{}}");
        lines.add(prompt("Why does checkout fail?"));
        firstAt = Instant.parse("2026-03-01T09:00:00Z").plusSeconds(seconds - 1).toString();
        lines.add(thinking());
        lines.add(text("Let me look at the logs."));
        lines.add(toolUse("t1", "Read"));
        lines.add(toolResult("t1", false));
        lines.add(assistant("claude-opus-4-8", Map.of("type", "text", "text", "  "), Map.of()));
        lines.add(text("Found it: the cart id is null."));
        lines.add(turnEnd());
        Instant firstUntil = Instant.parse("2026-03-01T09:00:00Z").plusSeconds(seconds - 1);
        lines.add(prompt("Fix it"));
        lines.add(assistant("claude-opus-4-8", Map.of("type", "text", "text", "Fixed."), Map.of()));
        lines.add(turnEnd());

        ClaudeCodeSession.Contents contents = read(LATER, lines.toArray(String[]::new));

        assertThat(contents.exchanges()).extracting(e -> e.chat().prompt(), e -> e.chat().response(),
                e -> e.chat().model()).containsExactly(
                        tuple("Why does checkout fail?", "Let me look at the logs.\n\nFound it: the cart id is null.",
                                MODEL),
                        tuple("Fix it", "Fixed.", "claude-opus-4-8"));
        assertThat(contents.exchanges().getFirst()).satisfies(e -> {
            assertThat(e.chat().at()).isEqualTo(Instant.parse(firstAt));
            assertThat(e.until()).as("the exchange's last line").isEqualTo(firstUntil);
            assertThat(e.chat().conversationId()).isEqualTo("s-1");
            assertThat(e.cwd()).isEqualTo(CWD);
        });
        assertThat(contents.savedByTool()).isZero();
        assertThat(contents.inProgress()).isZero();
        assertThat(contents.unreadableLines()).isZero();
    }

    @Test
    void leavesOutWhatThePersonDidNotType() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Plan the release"),
                text("Here is the plan."),
                turnEnd(),
                user("<task-notification>\n<task-id>b1</task-id>\n<status>completed</status>\n</task-notification>",
                        Map.of()),
                text("The build finished."),
                turnEnd(),
                user("Caveat: The messages below were generated by the user while running local commands.",
                        Map.of("isMeta", true)),
                user("<local-command-caveat>Caveat: local commands</local-command-caveat>", Map.of()),
                user("<local-command-stdout>Set model to Opus</local-command-stdout>", Map.of()),
                user("<bash-input>git status</bash-input>", Map.of()),
                user("<bash-stdout>clean</bash-stdout><bash-stderr></bash-stderr>", Map.of()),
                user("<system-reminder>The date changed.</system-reminder>", Map.of()),
                user("This session is being continued from a previous conversation that ran out of context.",
                        Map.of("isCompactSummary", true, "isVisibleInTranscriptOnly", true)),
                user("This session is being continued from a previous conversation that ran out of context.",
                        Map.of()),
                user("Summary of the work so far: the plan is ready.", Map.of("isCompactSummary", true)),
                user(List.of(Map.of("type", "text", "text", "[Request interrupted by user]")), Map.of()),
                user("Hi from the other session", Map.of("origin", Map.of("kind", "peer", "from", "a1"))),
                user("Explore the repo", Map.of("isSidechain", true)),
                assistant(MODEL, Map.of("type", "text", "text", "A subagent's notes."), Map.of("isSidechain", true)),
                assistant("<synthetic>", Map.of("type", "text", "text", "No response requested."), Map.of()),
                assistant(MODEL, Map.of("type", "text", "text", "API Error: 529 Overloaded"),
                        Map.of("isApiErrorMessage", true)),
                "{\"type\":\"api-request-blob\",\"hash\":\"h\",\"message\":{\"role\":\"user\",\"content\":\"Not mine\"}}",
                "{\"type\":\"last-prompt\",\"lastPrompt\":\"Plan the release\",\"sessionId\":\"s-1\"}",
                prompt("Ship it"),
                text("Shipped."),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().prompt(), e -> e.chat().response())
                .containsExactly(tuple("Plan the release", "Here is the plan.\n\nThe build finished."),
                        tuple("Ship it", "Shipped."));
        assertThat(contents.inProgress()).isZero();
    }

    @Test
    void aScheduledPromptStartsItsOwnExchange() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Start the loop"),
                text("Scheduled."),
                turnEnd(),
                user("Feature loop: research, then build one feature.", Map.of("isMeta", true,
                        "promptSource", "system", "turnOrigin", "scheduled", "scheduledFireId", "f-1")),
                text("Built the AI tool filter."),
                turnEnd(),
                user("Base directory for this skill: C:\\skills\\tdd", Map.of("isMeta", true)),
                text("Following the skill."),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().prompt(), e -> e.chat().response())
                .containsExactly(tuple("Start the loop", "Scheduled."),
                        tuple("Feature loop: research, then build one feature.",
                                "Built the AI tool filter.\n\nFollowing the skill."));
    }

    @Test
    void skipsWhatClaudeCodeAlreadySavedThroughPromptBackup() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Saved by the connection"),
                text("Answer one."),
                toolUse("b1", "mcp__prompt-backup__backup_prompt"),
                toolResult("b1", false),
                text("Answer one."),
                turnEnd(),
                prompt("The connection was down"),
                text("Answer two."),
                toolUse("b2", "mcp__prompt-backup__backup_prompt"),
                toolResult("b2", true),
                turnEnd(),
                prompt("Never saved"),
                text("Answer three."),
                toolUse("x1", "mcp__other__backup_notes"),
                toolResult("x1", false),
                turnEnd());

        assertThat(prompts(contents)).containsExactly("The connection was down", "Never saved");
        assertThat(contents.savedByTool()).isEqualTo(1);
    }

    @Test
    void aSavedMessageIsFoundEvenWhenAnotherCameInBetween() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Fix the login bug"),
                text("Looking at the login form."),
                prompt("Also check the signup page"),
                text("Both are fixed."),
                backupCall("b1", "  fix the LOGIN bug\n"),
                toolResult("b1", false),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().prompt(), e -> e.chat().response())
                .as("the backup saved the message typed first, not the one queued while Claude worked")
                .containsExactly(tuple("Also check the signup page", "Both are fixed."));
        assertThat(contents.savedByTool()).isEqualTo(1);
    }

    @Test
    void aRepeatedMessageIsSavedOnlyWhereItWasBackedUp() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Push the code"),
                text("Pushed."),
                backupCall("b1", "Push the code"),
                toolResult("b1", false),
                turnEnd(),
                prompt("Push the code"),
                text("Pushed again."),
                turnEnd(),
                prompt("Push the code"),
                text("Pushed a third time."),
                backupCall("b2", "Push the code"),
                toolResult("b2", false),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().response()).containsExactly("Pushed again.");
        assertThat(contents.savedByTool()).isEqualTo(2);
    }

    @Test
    void aBackupSentTwiceSavesOneExchange() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Push the code"),
                text("Pushed."),
                turnEnd(),
                prompt("Push the code"),
                text("Pushed again."),
                backupCall("b1", "Push the code"),
                toolResult("b1", false),
                backupCall("b2", "Push the code"),
                toolResult("b2", false),
                turnEnd());

        assertThat(contents.exchanges()).as("the second call repeats the first; the earlier question was never saved")
                .extracting(e -> e.chat().response()).containsExactly("Pushed.");
        assertThat(contents.savedByTool()).isEqualTo(1);
    }

    @Test
    void aSavedMessageWordedDifferentlyStillCounts() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("pls fix teh build"),
                text("Fixed the build."),
                backupCall("b1", "Please fix the build"),
                toolResult("b1", false),
                turnEnd(),
                prompt("Thanks"),
                text("You're welcome."),
                turnEnd());

        assertThat(contents.exchanges()).as("a backup that matches no message saves the one it was called for")
                .extracting(e -> e.chat().prompt()).containsExactly("Thanks");
        assertThat(contents.savedByTool()).isEqualTo(1);
    }

    @Test
    void aSlashCommandBecomesItsCommandLine() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("<command-message>review is running…</command-message>\n<command-name>/review</command-name>\n"
                        + "<command-args>PR 12, carefully</command-args>"),
                user("Review the pull request below…", Map.of("isMeta", true)),
                text("Looks good."),
                turnEnd(),
                prompt("<command-name>/model</command-name>\n<command-message>model</command-message>\n"
                        + "<command-args></command-args>"),
                user("<local-command-stdout>Set model to Opus</local-command-stdout>", Map.of()),
                prompt("<command-name>compact</command-name>"),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().prompt(), e -> e.chat().response())
                .as("a command that got no answer from Claude (/model) is not a chat")
                .containsExactly(tuple("/review PR 12, carefully", "Looks good."));
    }

    @Test
    void theModelIsTheOneThatWroteTheAnswer() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt("Summarise the log"),
                assistant("claude-opus-4-8", Map.of("type", "text", "text", "Three errors, all timeouts."), Map.of()),
                assistant("claude-haiku-5-5", Map.of("type", "tool_use", "id", "t9", "name", "Read", "input", Map.of()),
                        Map.of()),
                turnEnd());

        assertThat(contents.exchanges()).extracting(e -> e.chat().model()).containsExactly("claude-opus-4-8");
    }

    @Test
    void anImageInAMessageLeavesAMarker() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                prompt(List.of(Map.of("type", "image", "source", Map.of("type", "base64", "data", "iVBOR")),
                        Map.of("type", "text", "text", "What is wrong here?"))),
                text("The button overlaps."),
                turnEnd());

        assertThat(prompts(contents)).containsExactly("[image not imported]\n\nWhat is wrong here?");
    }

    @Test
    void aTurnStillRunningIsLeftForTheNextImport() throws IOException {
        seconds = 0;
        String[] lines = {prompt("First"), text("One."), turnEnd(), prompt("Second"), text("Working on it…")};
        Instant last = Instant.parse("2026-03-01T09:00:04Z");

        ClaudeCodeSession.Contents running = read(last.plus(Duration.ofMinutes(20)), lines);
        assertThat(prompts(running)).containsExactly("First");
        assertThat(running.inProgress()).isEqualTo(1);

        ClaudeCodeSession.Contents abandoned = read(last.plus(ClaudeCodeSession.STILL_OPEN).plusSeconds(1), lines);
        assertThat(prompts(abandoned)).as("a session left long ago keeps its last exchange")
                .containsExactly("First", "Second");
        assertThat(abandoned.inProgress()).isZero();

        ClaudeCodeSession.Contents stopped = read(last.plus(Duration.ofMinutes(20)), prompt("First"), text("One."),
                user(List.of(Map.of("type", "text", "text", "[Request interrupted by user for tool use]")), Map.of()));
        assertThat(prompts(stopped)).as("a stopped turn has ended").containsExactly("First");
        assertThat(stopped.inProgress()).isZero();

        ClaudeCodeSession.Contents finished = read(last.plus(Duration.ofMinutes(20)), prompt("First"), text("One."),
                turnEnd());
        assertThat(prompts(finished)).as("a turn that ended a moment ago is complete").containsExactly("First");
        assertThat(finished.inProgress()).isZero();
    }

    @Test
    void aBrokenLineIsCountedAndTheRestIsRead() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER, prompt("Hello"), text("Hi."), turnEnd(), "",
                "{\"type\":\"assistant\",\"mess");

        assertThat(prompts(contents)).containsExactly("Hello");
        assertThat(contents.unreadableLines()).isEqualTo(1);

        ClaudeCodeSession.Contents marked = read(LATER, "\uFEFF" + prompt("Hello"), text("Hi."), turnEnd());
        assertThat(prompts(marked)).as("a byte-order mark before the first line").containsExactly("Hello");
        assertThat(marked.unreadableLines()).isZero();
    }

    @Test
    void textBeforeTheFirstMessageBelongsToNoExchange() throws IOException {
        ClaudeCodeSession.Contents contents = read(LATER,
                user("This session is being continued from a previous conversation.", Map.of("isCompactSummary", true)),
                text("Continuing the task."), turnEnd());

        assertThat(contents.exchanges()).isEmpty();
    }

    @Test
    void theWorkspaceIsTheProjectFolder() {
        assertThat(ClaudeCodeSession.workspaceName("C:\\prabhu\\projects\\prompt-store")).isEqualTo("prompt-store");
        assertThat(ClaudeCodeSession.workspaceName("/home/ana/code/shop-api/")).isEqualTo("shop-api");
        assertThat(ClaudeCodeSession.workspaceName("C:\\")).isNull();
        assertThat(ClaudeCodeSession.workspaceName("/")).isNull();
        assertThat(ClaudeCodeSession.workspaceName(" ")).isNull();
        assertThat(ClaudeCodeSession.workspaceName(null)).isNull();
        assertThat(ClaudeCodeSession.workspaceName("/w/" + "x".repeat(256))).isNull();
    }
}
