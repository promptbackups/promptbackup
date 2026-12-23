package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.BufferedOutputStream;
import java.io.IOException;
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

/**
 * Import from VS Code with sessions far larger than the server's memory: {@code mvn test -Pcopilot-heap-test} (the
 * profile in pom.xml sets a 256 MB heap, this test and {@code promptstore.heapTest=true}). Every session is made up
 * here, sent over HTTP as the page sends it.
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
        Path part = dir.resolve("part");
        try (OutputStream out = Files.newOutputStream(part)) {
            out.write(("{\"folders\":{},\"files\":[{\"folder\":null,\"name\":\"big." + format + "\",\"size\":" + size
                    + ",\"modified\":" + (T0 + 86_400_000) + ",\"transferred\":false}]}\n")
                    .getBytes(StandardCharsets.UTF_8));
            Files.copy(session, out);
        }
        Files.delete(session);
        long start = System.nanoTime();
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/import/copilot"))
                .POST(HttpRequest.BodyPublishers.ofFile(part)).build(), HttpResponse.BodyHandlers.ofString());
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("Copilot heap test: %s of %d MB imported in %d ms (heap %d MB)%n", format, size / MB, ms,
                Runtime.getRuntime().maxMemory() / MB);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(json.readTree(response.body()).get("added").asInt()).as(response.body()).isEqualTo(chats);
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
