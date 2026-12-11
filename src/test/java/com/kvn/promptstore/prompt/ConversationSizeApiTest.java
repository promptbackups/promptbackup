package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * How long a conversation has grown, for the meter on the page it is read on: its questions, its characters and an
 * estimate of its tokens over every question and answer, the same estimate as "Continue in a new chat" (app.js
 * tokenEstimate: about 4 characters a token in English and code, 2 in other scripts, 1 in Chinese, Japanese and
 * Korean).
 */
class ConversationSizeApiTest extends ApiTestSupport {

    /** Every script the estimate tells apart, and the edges of the wide ranges: 1 ASCII, 7 wide, 7 other. */
    static final String EDGES = "⹿⺀鿿ꀀ가힯ힰ豈﫿ﬀ"
            + "😀" + "𠀀" + "\u007F" + "\u0080";

    private long backup(String workspace, String prompt, String response, String source, String conversationId,
            String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult size(long id) {
        return get("/api/prompts/{id}/conversation/size", id);
    }

    @Test
    void countsEveryQuestionAndAnswerOfTheConversationFromAnyOfItsChats() {
        long first = backup("alpha", "abcd", "x".repeat(400), "chatgpt-export", "c1", "2026-12-01T10:00:00Z");
        long second = backup("alpha", "efgh", "y".repeat(400), "chatgpt-export", "c1", "2026-12-01T10:10:00Z");
        long third = backup("alpha", "ijkl", "z".repeat(400), "chatgpt-export", "c1", "2026-12-01T10:20:00Z");
        backup("alpha", "Another conversation", "o".repeat(4000), "chatgpt-export", "c2", "2026-12-01T10:15:00Z");
        backup("beta", "Same id, another workspace", "w".repeat(4000), "chatgpt-export", "c1",
                "2026-12-01T10:16:00Z");

        for (long id : new long[] {first, second, third}) {
            MvcTestResult result = size(id);
            assertThat(result).hasStatusOk();
            assertThat(readLong(result, "$.questions")).isEqualTo(3);
            assertThat(readLong(result, "$.characters")).isEqualTo(3 * 404);
            assertThat(readLong(result, "$.tokens")).isEqualTo(303); // 1,212 characters of English and code / 4
        }
    }

    @Test
    void countsOtherScriptsTheWayContinueInANewChatDoes() {
        // the same texts as the page test "Conversation length: the same estimate as Continue in a new chat"
        long mixed = backup("alpha", "abcd привет", "你好世界 안녕 😀𠀀", "claude-export", "m1",
                "2026-12-01T10:00:00Z");
        backup("alpha", "ok", "fine", "claude-export", "m1", "2026-12-01T10:05:00Z");
        // ASCII 13, other 7 (6 Cyrillic and an emoji), wide 7: 13/4 + 7/2 + 7 = 13.75, so 14
        assertThat(readLong(size(mixed), "$.characters")).isEqualTo(27);
        assertThat(readLong(size(mixed), "$.tokens")).isEqualTo(14);

        long edges = backup("alpha", EDGES, "x", "claude-export", "e1", "2026-12-01T11:00:00Z");
        // ASCII 2, wide 7, other 7: 2/4 + 7/2 + 7 = 11
        assertThat(readLong(size(edges), "$.questions")).isEqualTo(1);
        assertThat(readLong(size(edges), "$.characters")).isEqualTo(16);
        assertThat(readLong(size(edges), "$.tokens")).isEqualTo(11);
    }

    @Test
    void eachEdgeOfTheWideRangesCountsAsThePageCountsIt() {
        // eight of a character: 2 tokens in English and code, 4 in other scripts, 8 in Chinese, Japanese and Korean
        // (the same table as the page test "Conversation length: ... as the server counts it")
        Map<String, Integer> edges = new java.util.LinkedHashMap<>();
        edges.put("\u007F", 2);
        edges.put("\u0080", 4);
        edges.put("⹿", 4);
        edges.put("⺀", 8);
        edges.put("鿿", 8);
        edges.put("ꀀ", 4);
        edges.put("가", 8);
        edges.put("힯", 8);
        edges.put("ힰ", 4);
        edges.put("", 4);
        edges.put("豈", 8);
        edges.put("﫿", 8);
        edges.put("ﬀ", 4);
        edges.put("😀", 4); // U+1F600, an emoji
        edges.put("🯰", 4); // U+1FBF0
        edges.put("𠀀", 8); // U+20000
        int n = 0;
        for (Map.Entry<String, Integer> edge : edges.entrySet()) {
            String four = edge.getKey().repeat(4);
            long id = backup("alpha", four, four, "claude-export", "edge-" + n++, "2026-12-01T12:00:00Z");
            MvcTestResult result = size(id);
            String code = "U+" + Integer.toHexString(edge.getKey().codePointAt(0)).toUpperCase();
            assertThat(readLong(result, "$.characters")).as(code).isEqualTo(8);
            assertThat(readLong(result, "$.tokens")).as(code).isEqualTo(edge.getValue().longValue());
        }
    }

    @Test
    void aChatOnItsOwnIsItsOwnSizeAndAMissingOneIsNotFound() {
        long alone = backup("alpha", "Just one", "answer", "claude-code-mcp", null, "2026-12-01T10:00:00Z");

        MvcTestResult result = size(alone);
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.questions")).isEqualTo(1);
        assertThat(readLong(result, "$.characters")).isEqualTo(14);
        assertThat(readLong(result, "$.tokens")).isEqualTo(4);

        assertThat(size(alone + 1000)).hasStatus(404);
    }

    @Test
    void aThousandQuestionsAreWorkedOutQuickly() {
        long first = backup("alpha", "Q", "seed", "chatgpt-export", "long", "2026-01-01T00:00:00Z");
        long workspace = readLong(get("/api/prompts/{id}", first), "$.workspaceId");
        // 999 more: each question 1 character, each answer 3,000 of English and code and 6 Cyrillic
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, conversation_id, source,
                                         created_at)
                select :ws, 'Q', repeat('abcd', 750) || 'привет', 'long-' || g, 'long', 'chatgpt-export',
                       timestamptz '2026-01-01T00:00:00Z' + make_interval(mins => g)
                from generate_series(1, 999) g""").param("ws", workspace).update();

        MvcTestResult result = size(first);
        assertThat(readLong(result, "$.questions")).isEqualTo(1000);
        assertThat(readLong(result, "$.characters")).isEqualTo(5 + 999L * 3007);
        // ASCII 5 + 999 * 3,001 = 2,998,004 -> 749,501; other 999 * 6 = 5,994 -> 2,997: 752,498
        assertThat(readLong(result, "$.tokens")).isEqualTo(752_498);
        assertThat(best(first)).isLessThan(250);
    }

    /** The fastest of three calls after a first one, in milliseconds. */
    private long best(long id) {
        assertThat(size(id)).hasStatusOk();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            assertThat(size(id)).hasStatusOk();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        System.out.println("conversation size, 1,000 questions: " + best + " ms");
        return best;
    }
}
