package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * Import from VS Code with sessions far larger than the server's memory, every one made up here and sent over HTTP as
 * the page sends it. {@code mvn test -Pcopilot-heap-test}: sessions of a gigabyte, mostly tool output, in a 256 MB
 * heap (the {@code a...} tests). {@code mvn test -Pcopilot-cap-test}: sessions with as much chat text as the import
 * takes, and more, in the installed service's 512 MB (the {@code cap...} tests).
 */
@EnabledIfSystemProperty(named = "promptstore.heapTest", matches = "true")
class CopilotHeapTest extends ApiTestSupport {

    private static final long T0 = Instant.parse("2026-03-01T09:00:00Z").toEpochMilli();
    private static final long MB = 1024 * 1024;
    private static final int TURNS = 683;
    /** A request with an answer of tens of megabytes. */
    private static final int LONG_TURN = 400;
    private static final int LONG_ANSWER = 30 * 1024 * 1024;

    @LocalServerPort
    private int port;

    @TempDir
    private Path dir;

    /** A dash outside Latin-1 in every sixteen characters: Java then keeps the answer at two bytes a character. */
    private static final String WIDE = "0123456789abcde\u2014";

    private static void assertInstalledServicesHeap() {
        assertThat(Runtime.getRuntime().maxMemory()).as("run with -Pcopilot-cap-test").isLessThanOrEqualTo(512 * MB);
    }

    @Test
    void capThirtyAnswersOfTenMillionCharactersAreRefusedAsTooLargeAndTheServiceGoesOn() throws Exception {
        assertInstalledServicesHeap();

        JsonNode refused = send("big.json", session(30, 10_000_000));

        assertThat(refused.get("tooLarge").asInt()).isEqualTo(1);
        assertThat(refused.get("added").asInt()).isZero();
        assertThat(send("big.json", session(2, 100)).get("added").asInt()).isEqualTo(2);
    }

    @Test
    void capOneAnswerInTwoLongPiecesIsRefusedAsTooLargeAndTheServiceGoesOn() throws Exception {
        assertInstalledServicesHeap();
        Path file = dir.resolve("cap.json");
        try (Writer out = writer(file)) {
            out.write("{\"version\":3,\"sessionId\":\"big\",\"creationDate\":" + T0 + ",\"requests\":[{\"requestId\":"
                    + "\"r0\",\"timestamp\":" + T0 + ",\"message\":{\"text\":\"Question\"},\"response\":[{\"value\":\"");
            repeat(out, WIDE, 49_400_000);
            out.write("\"},{\"kind\":\"toolInvocationSerialized\",\"toolId\":\"t\"},{\"value\":\"");
            repeat(out, WIDE, 49_400_000);
            out.write("\"}],\"modelState\":{\"value\":1,\"completedAt\":" + (T0 + 1000) + "}}]}");
        }

        JsonNode refused = send("big.json", file);

        assertThat(refused.get("tooLarge").asInt()).as(refused.toString()).isEqualTo(1);
        assertThat(refused.get("added").asInt()).isZero();
        assertThat(send("big.json", session(2, 100)).get("added").asInt()).isEqualTo(2);
    }

    @Test
    void capSessionsJustUnderTheMostTextImport() throws Exception {
        assertInstalledServicesHeap();

        assertThat(send("big.json", session(10, 9_900_000)).get("added").asInt()).isEqualTo(10);
        cleanUp();
        assertThat(send("big.json", session(2, 49_500_000)).get("added").asInt()).isEqualTo(2);
        cleanUp();
        assertThat(send("big.jsonl", log(10, 9_900_000)).get("added").asInt()).isEqualTo(10);
    }

    @Test
    void capACutCopyAndTheWholeOneNearTheMostImportTogether() throws Exception {
        assertInstalledServicesHeap();
        Path whole = session(10, 9_900_000);
        Path cut = dir.resolve("cut.json");
        // the newer copy, cut inside its last request: both copies' text is held while they are merged
        try (InputStream in = Files.newInputStream(whole); OutputStream out = Files.newOutputStream(cut)) {
            long left = Files.size(whole) - 1_000;
            byte[] buffer = new byte[1 << 16];
            while (left > 0) {
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                out.write(buffer, 0, n);
                left -= n;
            }
        }

        JsonNode result = send("big.json", cut, whole);

        assertThat(result.get("added").asInt()).as(result.toString()).isEqualTo(10);
        assertThat(result.get("cutShort").asInt()).isEqualTo(1);
    }

    private void cleanUp() {
        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
    }

    /** A .json session of {@code turns} requests, each answered with {@code length} characters. */
    private Path session(int turns, int length) throws IOException {
        Path file = dir.resolve("cap.json");
        try (Writer out = writer(file)) {
            out.write("{\"version\":3,\"sessionId\":\"big\",\"creationDate\":" + T0 + ",\"requests\":[");
            for (int i = 0; i < turns; i++) {
                out.write(i == 0 ? "" : ",");
                answered(out, i, length);
            }
            out.write("]}");
        }
        return file;
    }

    /** The same as a log: a request added at a time, its answer then written again whole, as a growing one is. */
    private Path log(int turns, int length) throws IOException {
        Path file = dir.resolve("cap.jsonl");
        try (Writer out = writer(file)) {
            out.write("{\"kind\":0,\"v\":{\"version\":3,\"sessionId\":\"big\",\"creationDate\":" + T0
                    + ",\"requests\":[]}}\n");
            for (int i = 0; i < turns; i++) {
                out.write("{\"kind\":2,\"k\":[\"requests\"],\"v\":[");
                answered(out, i, length);
                out.write("]}\n{\"kind\":2,\"k\":[\"requests\"," + i + ",\"response\"],\"i\":0,\"v\":[{\"value\":\"");
                repeat(out, WIDE, length);
                out.write("\"}]}\n");
            }
        }
        return file;
    }

    private static Writer writer(Path file) throws IOException {
        return new OutputStreamWriter(new BufferedOutputStream(Files.newOutputStream(file), 1 << 16),
                StandardCharsets.UTF_8);
    }

    private static void answered(Writer out, int i, int length) throws IOException {
        out.write("{\"requestId\":\"r" + i + "\",\"timestamp\":" + (T0 + i * 60_000L) + ",\"message\":{\"text\":\"Question "
                + i + "\"},\"response\":[{\"value\":\"Answer " + i + " ");
        repeat(out, WIDE, length);
        out.write("\"}],\"modelState\":{\"value\":1,\"completedAt\":" + (T0 + i * 60_000L + 1000) + "}}");
    }

    /** Sends one session file as the page does; the import's answer. */
    private JsonNode send(String name, Path session) throws Exception {
        return send(name, new Path[] {session});
    }

    /** The same with copies of the session from two folders, the newest first. */
    private JsonNode send(String name, Path newer, Path older) throws Exception {
        return send(name, new Path[] {newer, older});
    }

    private JsonNode send(String name, Path[] copies) throws Exception {
        Path part = dir.resolve("part");
        StringBuilder files = new StringBuilder();
        for (int i = 0; i < copies.length; i++) {
            files.append(i == 0 ? "" : ",").append("{\"folder\":\"f" + i + "\",\"name\":\"" + name + "\",\"size\":"
                    + Files.size(copies[i]) + ",\"modified\":" + (T0 + 86_400_000 - i * 1000)
                    + ",\"transferred\":false}");
        }
        try (OutputStream out = Files.newOutputStream(part)) {
            out.write(("{\"folders\":{},\"files\":[" + files + "]}\n").getBytes(StandardCharsets.UTF_8));
            for (Path copy : copies) {
                Files.copy(copy, out);
                Files.delete(copy);
            }
        }
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/import/copilot"))
                .POST(HttpRequest.BodyPublishers.ofFile(part)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body());
    }

    @Test
    void aGigabyteSessionOfToolOutputKeepsEveryRequestAndAnswerInEitherFormat() throws Exception {
        assertThat(Runtime.getRuntime().maxMemory()).as("run with -Pcopilot-heap-test: a larger heap proves nothing")
                .isLessThanOrEqualTo(256 * MB);
        for (String format : List.of("json", "jsonl")) {
            jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
            importSession(format, 0);
            List<String> without = chats();
            jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
            importSession(format, 1024 * MB);

            assertThat(chats()).as(format).hasSize(without.size()).containsExactlyElementsOf(without);
        }
    }

    @Test
    void aSessionOf640MegabytesImportsInUnderTwoMinutes() throws Exception {
        long ms = importSession("jsonl", 640 * MB);

        assertThat(ms).isLessThan(120_000);
    }

    /** Each chat as kept: a digest of the question and of the answer byte for byte, the model and the date. */
    private List<String> chats() {
        return jdbc.sql("select concat_ws('|', md5(prompt), md5(response), octet_length(response), model, created_at) "
                + "from prompt_entry order by created_at, id").query(String.class).list();
    }

    private long importSession(String format, long toolOutput) throws Exception {
        Path session = dir.resolve("big." + format);
        int chats = write(session, format.equals("jsonl"), toolOutput);
        long size = Files.size(session);
        long start = System.nanoTime();
        JsonNode result = send("big." + format, session);
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("Copilot heap test: %s of %d MB imported in %d ms (heap %d MB)%n", format, size / MB, ms,
                Runtime.getRuntime().maxMemory() / MB);
        assertThat(result.get("added").asInt()).as(result.toString()).isEqualTo(chats);
        return ms;
    }

    /**
     * Writes a session of {@link #TURNS} requests, {@code toolOutput} bytes of it one tool result in the first; a
     * .jsonl has the first half in its first line, the rest added line by line, then an edit and an undo. Returns how
     * many chats it shows at the end.
     */
    private int write(Path file, boolean log, long toolOutput) throws IOException {
        try (Writer out = new OutputStreamWriter(new BufferedOutputStream(Files.newOutputStream(file), 1 << 16),
                StandardCharsets.UTF_8)) {
            out.write(log ? "{\"kind\":0,\"v\":" : "");
            out.write("{\"version\":3,\"sessionId\":\"big\",\"creationDate\":" + T0 + ",\"requests\":[");
            int first = log ? TURNS / 2 : TURNS;
            for (int i = 0; i < first; i++) {
                out.write(i == 0 ? "" : ",");
                request(out, i, i == 0 ? toolOutput : 0);
            }
            out.write("]}");
            if (!log) {
                return TURNS;
            }
            out.write("}\n");
            for (int i = first; i < TURNS; i++) {
                out.write("{\"kind\":2,\"k\":[\"requests\"],\"v\":[");
                request(out, i, 0);
                out.write("]}\n");
            }
            // an edit of an earlier answer, then the last two requests undone and another sent in their place
            out.write("{\"kind\":2,\"k\":[\"requests\",1,\"response\"],\"v\":[{\"value\":\" Edited.\"}]}\n");
            out.write("{\"kind\":2,\"k\":[\"requests\"],\"i\":" + (TURNS - 2) + ",\"v\":[");
            request(out, TURNS, 0);
            out.write("]}\n");
            return TURNS - 1;
        }
    }

    private void request(Writer out, int i, long toolOutput) throws IOException {
        out.write("{\"requestId\":\"r" + i + "\",\"timestamp\":" + (T0 + i * 60_000L) + ",\"message\":{\"text\":\""
                + "Question " + i + " \\n caf\u00e9 \uD83D\uDE00\"},\"response\":[{\"value\":\"Answer " + i
                + " \\t \u00fc. ");
        if (i == LONG_TURN) {
            repeat(out, "0123456789abcdef", LONG_ANSWER);
        }
        out.write("\"}");
        if (toolOutput > 0) {
            out.write(",{\"kind\":\"toolInvocationSerialized\",\"resultDetails\":{\"output\":\"");
            repeat(out, "tool output line \\n", toolOutput / 2);
            out.write("\"}}");
        }
        out.write("],\"result\":{\"metadata\":{\"resolvedModel\":\"gpt-4.1\",\"toolCallRounds\":[{\"response\":\"");
        if (toolOutput > 0) {
            repeat(out, "file contents ", toolOutput / 2);
        }
        out.write("\"}]}},\"modelState\":{\"value\":1,\"completedAt\":" + (T0 + i * 60_000L + 1000) + "}}");
    }

    private static void repeat(Writer out, String text, long length) throws IOException {
        String block = text.repeat(4096);
        for (long written = 0; written < length; written += block.length()) {
            out.write(block);
        }
    }
}
