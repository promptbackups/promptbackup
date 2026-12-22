package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Claude Code sessions kept automatically: Claude Code's SessionEnd hook hands each session to
 * {@code POST /api/claude-code/sessions}, which imports it like Backup & restore's import and remembers the hand-over for
 * the line in Backup & restore; keeping can be turned off there (PBACKUP-10).
 */
class ClaudeCodeKeepingApiTest extends ApiTestSupport {

    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");
    private static final String CWD = "C:\\work\\shop-api";

    @BeforeEach
    void nothingKeptYet() {
        jdbc.sql("delete from claude_code_keeping").update();
    }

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

    private String answer(Instant at, String text) {
        return line("assistant", at, ",\"message\":{\"id\":\"m\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                + "\"content\":[{\"type\":\"text\",\"text\":" + quote(text) + "}]}");
    }

    private String turnEnd(Instant at) {
        return line("system", at, ",\"subtype\":\"turn_duration\",\"durationMs\":900");
    }

    /** The first {@code turns} of a session of three questions, as Claude Code writes them. */
    private byte[] session(Instant start, int turns) {
        String[] questions = {"Why does checkout fail?", "Fix it", "Add a test"};
        String[] answers = {"The cart id is null.", "Fixed.", "Added CheckoutTest."};
        StringBuilder text = new StringBuilder("{\"type\":\"summary\",\"summary\":\"Checkout bug\",\"leafUuid\":\"u-1\"}");
        for (int i = 0; i < turns; i++) {
            Instant at = start.plusSeconds(60L * i);
            text.append('\n').append(prompt(at, questions[i])).append('\n').append(answer(at.plusSeconds(5), answers[i]))
                    .append('\n').append(turnEnd(at.plusSeconds(6)));
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private MvcTestResult handOver(String round, byte[] body) {
        return mvc.post().uri("/api/claude-code/sessions").param("round", round).contentType(NDJSON).content(body)
                .exchange();
    }

    private MvcTestResult keeping() {
        return get("/api/claude-code/keeping");
    }

    private long chats() {
        return jdbc.sql("select count(*) from prompt_entry").query(Long.class).single();
    }

    @Test
    void anAnswerHoldingANullCharacterNeverFailsTheHandOver() {
        Instant start = Instant.parse("2026-03-05T09:00:00Z");
        // U+0000 as the session file holds it: the JSON escape
        byte[] session = String.join("\n", prompt(start, "Why does checkout fail on Mondays?"),
                answer(start.plusSeconds(5), "Because@NUL cold.").replace("@NUL", "\\u0000"),
                turnEnd(start.plusSeconds(6)), prompt(start.plusSeconds(60), "And on Tuesdays?"),
                answer(start.plusSeconds(65), "It works."), turnEnd(start.plusSeconds(66))).getBytes(StandardCharsets.UTF_8);

        MvcTestResult kept = handOver("r-nul", session);

        // the hook hands the session over again at every run: it must not fail each time
        assertThat(kept).hasStatusOk();
        assertThat(readLong(kept, "$.skipped")).isEqualTo(1);
        assertThat(readLong(kept, "$.added")).isEqualTo(1);
        MvcTestResult status = keeping();
        assertThat(readLong(status, "$.sessionsKept")).isEqualTo(1);
        assertThat(readLong(status, "$.lastAdded")).isEqualTo(1);
        assertThat((String) read(status, "$.lastKeptAt")).isNotNull();
    }

    @Test
    void aSessionIdAndFolderHoldingANullCharacterNeverFailTheHandOver() {
        Instant start = Instant.parse("2026-03-05T10:00:00Z");
        byte[] session = String.join("\n", prompt(start, "Why does checkout fail on Mondays?"),
                answer(start.plusSeconds(5), "A cold cache."), turnEnd(start.plusSeconds(6)))
                .replace("\"sessionId\":\"s-1\"", "\"sessionId\":\"s-@NUL1\"").replace("shop-api\"", "shop@NUL-api\"")
                .replace("@NUL", "\\u0000").getBytes(StandardCharsets.UTF_8);

        // the hook hands the session over again at every run: it must not fail each time
        for (String round : List.of("r-1", "r-2")) {
            MvcTestResult kept = handOver(round, session);

            assertThat(kept).hasStatusOk();
            assertThat(readLong(kept, "$.added")).isEqualTo(round.equals("r-1") ? 1 : 0);
        }
        assertThat(jdbc.sql("select w.name || ' ' || coalesce(p.conversation_id, '-') from prompt_entry p "
                + "join workspace w on w.id = p.workspace_id").query(String.class).list())
                .containsExactly("Claude Code -");
    }

    @Test
    void nothingIsKeptBeforeTheFirstHandOver() {
        MvcTestResult status = keeping();

        assertThat(status).hasStatusOk();
        assertThat((Boolean) read(status, "$.turnedOff")).isFalse();
        assertThat((String) read(status, "$.lastKeptAt")).isNull();
        assertThat((String) read(status, "$.hookAddedAt")).isNull();
        assertThat(readLong(status, "$.lastAdded")).isZero();
        assertThat(readLong(status, "$.sessionsKept")).isZero();
    }

    @Test
    void aSessionHandedOverTwiceIsAddedOnce() {
        Instant start = Instant.parse("2026-12-01T09:00:00Z");

        MvcTestResult first = handOver("round-1", session(start, 3));
        MvcTestResult again = handOver("round-1", session(start, 3));

        assertThat(first).hasStatusOk();
        assertThat((String) read(first, "$.workspace")).isEqualTo("shop-api");
        assertThat(readLong(first, "$.added")).isEqualTo(3);
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(3);
        assertThat(chats()).isEqualTo(3);
        MvcTestResult status = keeping();
        assertThat((String) read(status, "$.lastKeptAt")).isNotNull();
        assertThat(readLong(status, "$.sessionsKept")).isEqualTo(2);
        assertThat(readLong(status, "$.lastAdded")).as("what one run of the hook added, over its sessions").isEqualTo(3);

        handOver("round-2", session(start, 3)); // the next session's run finds nothing new in this one

        assertThat(readLong(keeping(), "$.lastAdded")).isZero();
    }

    @Test
    void aSessionThatGrewAddsOnlyItsNewTurns() {
        Instant start = Instant.parse("2026-12-02T09:00:00Z");
        assertThat(readLong(handOver("round-1", session(start, 2)), "$.added")).isEqualTo(2);

        MvcTestResult grown = handOver("round-2", session(start, 3));

        assertThat(readLong(grown, "$.added")).isEqualTo(1);
        assertThat(readLong(grown, "$.alreadyThere")).isEqualTo(2);
        assertThat(chats()).isEqualTo(3);
        assertThat(readLong(keeping(), "$.lastAdded")).isEqualTo(1);
    }

    @Test
    void aChatAlsoSavedOverMcpIsNotAddedTwice() {
        Instant start = Instant.parse("2026-12-03T09:00:00Z");
        // Claude Code called backup_prompt while the second exchange ran
        assertThat(postJson("/api/prompts", Map.of("workspace", "shop-api", "prompt", "Fix it", "response", "Fixed.",
                "source", "claude-code-mcp", "capturedAt", start.plusSeconds(70)))).hasStatus(201);

        MvcTestResult result = handOver("round-1", session(start, 3));

        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(1);
        assertThat(chats()).isEqualTo(3);
    }

    @Test
    void turnedOffTheHookIsRefusedAndAddsNothingUntilConnectAiToolsTurnsItOnAgain() {
        MvcTestResult off = putJson("/api/claude-code/keeping", Map.of("turnedOff", true));
        assertThat(off).hasStatusOk();
        assertThat((Boolean) read(off, "$.turnedOff")).isTrue();
        assertThat((String) read(off, "$.turnedOffAt")).isNotNull();

        MvcTestResult refused = handOver("round-1", session(Instant.parse("2026-12-04T09:00:00Z"), 3));

        assertThat(refused).hasStatus(409);
        assertThat((String) read(refused, "$.detail")).contains("turned off");
        assertThat(chats()).isZero();
        assertThat(readLong(keeping(), "$.sessionsKept")).isZero();

        // the hook took itself out of Claude Code's settings and says so
        assertThat(mvc.post().uri("/api/claude-code/keeping/hook-removed").exchange()).hasStatusOk();
        assertThat((String) read(keeping(), "$.hookRemovedAt")).isNotNull();

        // PromptBackup - Connect AI tools puts the hook back: kept again
        MvcTestResult connected = mvc.post().uri("/api/claude-code/keeping/connected").exchange();
        assertThat(connected).hasStatusOk();
        assertThat((Boolean) read(connected, "$.turnedOff")).isFalse();
        assertThat((String) read(connected, "$.hookRemovedAt")).isNull();
        assertThat((String) read(connected, "$.hookAddedAt")).isNotNull();
        assertThat(handOver("round-2", session(Instant.parse("2026-12-04T09:00:00Z"), 3))).hasStatusOk();
        assertThat(chats()).isEqualTo(3);
    }

    @Test
    void turningOnAgainBeforeTheHookWentKeepsIt() {
        putJson("/api/claude-code/keeping", Map.of("turnedOff", true));

        MvcTestResult on = putJson("/api/claude-code/keeping", Map.of("turnedOff", false));

        assertThat((Boolean) read(on, "$.turnedOff")).isFalse();
        assertThat((String) read(on, "$.turnedOffAt")).isNull();
        assertThat(handOver("round-1", session(Instant.parse("2026-12-05T09:00:00Z"), 1))).hasStatusOk();
    }

    @Test
    void onlyClaudeCodeSessionsAreTaken() {
        MvcTestResult export = mvc.post().uri("/api/claude-code/sessions").param("round", "r")
                .contentType(MediaType.APPLICATION_JSON).content("[{\"title\":\"Hi\",\"mapping\":{}}]").exchange();
        MvcTestResult empty = mvc.post().uri("/api/claude-code/sessions").param("round", "r").contentType(NDJSON)
                .content(new byte[0]).exchange();

        assertThat(export).hasStatus(400);
        assertThat((String) read(export, "$.detail")).contains("Claude Code session");
        assertThat(empty).hasStatus(400);
        assertThat(chats()).isZero();
        assertThat(readLong(keeping(), "$.sessionsKept")).isZero();
    }

    @Test
    void aRoundNameIsKeptShort() {
        assertThat(handOver("x".repeat(65), session(Instant.parse("2026-12-06T09:00:00Z"), 1))).hasStatus(400);
        assertThat(chats()).isZero();
    }
}
