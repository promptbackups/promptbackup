package com.kvn.promptstore.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Largest first: the conversations that take the most space on this computer, each with its size: the bytes of its
 * questions and answers plus the stored files its chats show, each file once however often the conversation shows it.
 */
class LargestFirstApiTest extends ApiTestSupport {

    /** A PNG of exactly {@code size} bytes; {@code seed} makes each one different (a file is stored by its bytes). */
    static byte[] png(int size, int seed) {
        byte[] file = new byte[size];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(signature, 0, file, 0, signature.length);
        for (int i = signature.length; i < size; i++) {
            file[i] = (byte) (seed * 31 + i);
        }
        return file;
    }

    /** Stores a file; its id (the SHA-256 of its bytes). */
    String upload(byte[] file, String name) {
        MvcTestResult stored = mvc.post().uri("/api/attachments?filename=" + name).contentType("image/png")
                .content(file).exchange();
        assertThat(stored).hasStatus2xxSuccessful();
        return read(stored, "$.id");
    }

    private long chat(String workspace, String prompt, String response, String conversationId, String title,
            String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus2xxSuccessful();
        return readLong(saved, "$.id");
    }

    /** The bytes these texts take, as stored (UTF-8). */
    static long bytes(String... texts) {
        long n = 0;
        for (String text : texts) {
            n += text.getBytes(StandardCharsets.UTF_8).length;
        }
        return n;
    }

    private static List<Long> longs(MvcTestResult result, String path) {
        return ApiTestSupport.<List<Number>>read(result, path).stream().map(Number::longValue).toList();
    }

    @Test
    void largestFirstAddsUpTheTextAndTheFilesItsChatsShowEachFileOnce() {
        String big = upload(png(40_000, 1), "big.png"); // more than the long story: the files decide the order
        String small = upload(png(500, 2), "small.png");
        String gone = "0".repeat(64); // an address whose file isn't stored: nothing to count

        String draw = "Draw the chart";
        String drawn = "Here it is: ![chart](/api/attachments/" + big + "/chart.png)";
        long pictures = chat("alpha", draw, drawn, "p", "Charts", "2026-12-01T10:00:00Z");
        String again = "Again, like ![it](/api/attachments/" + big + ")";
        // the small one only by its id in capitals: still the same file
        String both = "With ![small](/api/attachments/" + small.toUpperCase() + "/s.png) and the big one once more "
                + "![chart](</api/attachments/" + big.toUpperCase() + "/chart.png>)";
        chat("alpha", again, both, "p", null, "2026-12-01T10:05:00Z");

        String story = "Write a long story";
        String told = "é".repeat(15_000); // 15,000 characters, 30,000 bytes: the size is in bytes
        long longOne = chat("alpha", story, told, "l", "A long story", "2026-12-02T10:00:00Z");

        String hi = "Hi ![lost](/api/attachments/" + gone + ")";
        long shortOne = chat("beta", hi, "Hello", "s", null, "2026-12-03T10:00:00Z");

        MvcTestResult found = get("/api/conversations?sort=largest");
        assertThat(found).hasStatusOk();
        assertThat(longs(found, "$.items[*].firstId")).containsExactly(pictures, longOne, shortOne);
        assertThat(longs(found, "$.items[*].bytes")).containsExactly(bytes(draw, drawn, again, both) + 40_000 + 500,
                bytes(story, told), bytes(hi, "Hello"));
        assertThat(longs(found, "$.items[*].files")).containsExactly(2L, 0L, 0L);

        // the other orders don't work it out
        for (String order : List.of("", "?sort=recent", "?sort=started", "?sort=questions", "?sort=name")) {
            MvcTestResult other = get("/api/conversations" + order);
            assertThat(list(other, "$.items[*].bytes")).as(order).containsOnlyNulls().hasSize(3);
            assertThat(list(other, "$.items[*].files")).as(order).containsOnlyNulls();
        }
    }

    @Test
    void aConversationsFilesAreThoseOfAllItsChatsAndAQuestionShowingOneCountsToo() {
        String file = upload(png(4_000, 3), "photo.png");
        String question = "What is in ![photo](/api/attachments/" + file + "/photo.png)?";
        long only = chat("alpha", question, "A cat.", "c", null, "2026-12-01T10:00:00Z");
        // chats saved without a conversation id, less than an hour apart: one session, its files counted once
        String first = "See ![a](/api/attachments/" + file + ")";
        long session = chat("alpha", first, "ok", null, null, "2026-12-02T10:00:00Z");
        chat("alpha", "and again", "![b](/api/attachments/" + file + "/b.png)", null, null, "2026-12-02T10:20:00Z");

        MvcTestResult found = get("/api/conversations?sort=largest");
        assertThat(longs(found, "$.items[*].firstId")).containsExactly(session, only);
        assertThat(longs(found, "$.items[*].bytes")).containsExactly(
                bytes(first, "ok", "and again", "![b](/api/attachments/" + file + "/b.png)") + 4_000,
                bytes(question, "A cat.") + 4_000);
        assertThat(longs(found, "$.items[*].files")).containsExactly(1L, 1L);
    }

    @Test
    void largestFirstWorksWithSearchAWorkspaceAndPagesTiesGoingToTheOneUsedLast() {
        // four of the same size in alpha, used at different times
        long k1 = chat("alpha", "Kafka question 1", "Answer 1", "k1", null, "2026-12-01T10:00:00Z");
        long k2 = chat("alpha", "Kafka question 2", "Answer 2", "k2", null, "2026-12-04T10:00:00Z");
        long k3 = chat("alpha", "Kafka question 3", "Answer 3", "k3", null, "2026-12-02T10:00:00Z");
        long k4 = chat("alpha", "Kafka question 4", "Answer 4", "k4", null, "2026-12-03T10:00:00Z");
        long bigger = chat("alpha", "Kafka question 5", "A longer answer than the others", "k5", null,
                "2026-11-01T10:00:00Z");
        chat("alpha", "Postgres question", "x".repeat(5_000), "p1", null, "2026-12-05T10:00:00Z");
        chat("beta", "Kafka in beta", "y".repeat(9_000), "b1", null, "2026-12-05T10:00:00Z");
        long alpha = readLong(get("/api/prompts/{id}", k1), "$.workspaceId");

        String query = "/api/conversations?sort=largest&q=kafka&workspaceId=" + alpha;
        MvcTestResult all = get(query);
        assertThat(longs(all, "$.items[*].firstId")).containsExactly(bigger, k2, k4, k3, k1);
        assertThat(readLong(all, "$.total")).isEqualTo(5);

        MvcTestResult first = get(query + "&size=2&page=0");
        MvcTestResult second = get(query + "&size=2&page=1");
        MvcTestResult third = get(query + "&size=2&page=2");
        assertThat(longs(first, "$.items[*].firstId")).containsExactly(bigger, k2);
        assertThat(longs(second, "$.items[*].firstId")).containsExactly(k4, k3);
        assertThat(longs(third, "$.items[*].firstId")).containsExactly(k1);
        assertThat(readLong(third, "$.total")).isEqualTo(5);
    }

    @Test
    void aPinnedConversationStaysOnTopAndAnUnknownOrderNamesLargest() {
        long small = chat("alpha", "Small", "s", "a", null, "2026-12-01T10:00:00Z");
        long large = chat("alpha", "Large", "l".repeat(2_000), "b", null, "2026-12-01T11:00:00Z");
        assertThat(mvc.put().uri("/api/prompts/{id}/pinned", small).exchange()).hasStatus2xxSuccessful();

        MvcTestResult found = get("/api/conversations?sort=largest");
        assertThat(longs(found, "$.items[*].firstId")).containsExactly(small, large);
        assertThat(longs(found, "$.items[*].bytes")).containsExactly(bytes("Small", "s"), 2_005L);

        MvcTestResult refused = get("/api/conversations?sort=biggest");
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("largest (the most space first)");
    }
}
