package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

class PromptSearchTest extends ApiTestSupport {

    long e1, e2, e3, e4, e5, e6;

    @BeforeEach
    void seed() {
        e1 = add("alpha", "How do I configure Kafka retry with a dead letter topic?",
                "Use @RetryableTopic and a DLT. Spring Kafka retries failed messages.", "gpt-5.1", List.of("kafka", "spring"));
        e2 = add("alpha", "Explain @Transactional propagation in Spring",
                "REQUIRES_NEW suspends the current transaction.", "claude-opus-5-5", List.of("spring", "jpa"));
        e3 = add("beta", "Postgres full text search tips",
                "Use tsvector and GIN indexes; letters dead or alive are stemmed.", "gpt-5.1", List.of("postgres"));
        e4 = add("beta", "What is 100% coverage?", "Coverage of 1000 lines means nothing.", null, List.of("testing"));
        e5 = add("gamma", "kafka consumer lag", "Check partitions and offsets.", null, List.of("kafka"));
        e6 = add("gamma", "random question", "The answer mentions kafka only in the response.", null, List.of());
        // deterministic dates: e1 oldest ... e6 newest, all at midday *today* (session time zone = JVM zone), so the
        // whole-day date filters hold at any time of day (review finding: "now() - 60 min" broke between 00:00-01:00)
        long[] ids = {e1, e2, e3, e4, e5, e6};
        for (int i = 0; i < ids.length; i++) {
            jdbc.sql("""
                    update prompt_entry
                    set created_at = date_trunc('day', now()) + interval '12 hours' + make_interval(secs => ?)
                    where id = ?""").params(i, ids[i]).update();
        }
    }

    private long add(String ws, String prompt, String response, String model, List<String> tags) {
        var body = new HashMap<String, Object>(Map.of("workspace", ws, "prompt", prompt, "response", response, "tags", tags));
        if (model != null) {
            body.put("model", model);
        }
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    /** Request params as alternating name/value pairs; MockMvc encodes them exactly once. */
    private MvcTestResult raw(String... params) {
        var request = mvc.get().uri("/api/prompts/search");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private MvcTestResult search(String... params) {
        var result = raw(params);
        assertThat(result).hasStatusOk();
        return result;
    }

    private List<Long> ids(String... params) {
        return ApiTestSupport.<Number>list(search(params), "$.items[*].id").stream().map(Number::longValue).toList();
    }

    @Test
    void emptyQueryReturnsAllNewestFirstWithTiming() {
        var result = search();
        assertThat(readLong(result, "$.total")).isEqualTo(6);
        assertThat(ids()).containsExactly(e6, e5, e4, e3, e2, e1);
        assertThat(readLong(result, "$.tookMs")).isGreaterThanOrEqualTo(0);
    }

    @Test
    void phraseMatchesOnlyAdjacentWords() {
        assertThat(ids("q", "\"dead letter\"")).containsExactly(e1);
    }

    @Test
    void minusExcludes() {
        assertThat(ids("q", "kafka -spring")).containsExactlyInAnyOrder(e5, e6);
    }

    @Test
    void orMatchesEither() {
        assertThat(ids("q", "postgres OR coverage")).containsExactlyInAnyOrder(e3, e4);
    }

    @Test
    void stemmingMatchesRetriesForRetry() {
        assertThat(ids("q", "retries")).containsExactly(e1);
    }

    @Test
    void caretLiteralRequiresVerbatimSubstring() {
        assertThat(ids("q", "^@Transactional")).containsExactly(e2);
        assertThat(ids("q", "spring ^@RetryableTopic")).containsExactly(e1);
        assertThat(ids("q", "kafka -^@RetryableTopic")).containsExactlyInAnyOrder(e5, e6);
    }

    @Test
    void stopWordOnlyQueryFallsBackToSubstring() {
        // "the" yields an empty tsquery → scoped case-insensitive substring match instead of an error or "everything"
        assertThat(ids("q", "the")).containsExactlyInAnyOrder(e2, e6);
    }

    @Test
    void prefixTermsMatchWordStarts() {
        assertThat(ids("q", "kaf")).containsExactlyInAnyOrder(e1, e5, e6);
        assertThat(ids("q", "kafka consum")).containsExactly(e5);
    }

    @Test
    void junkQueryFallsBackToSubstring() {
        long cpp = add("delta", "C++ templates vs generics", "Use concepts.", null, List.of());
        assertThat(ids("q", "++")).containsExactly(cpp);
        assertThat(ids("q", "!!!")).isEmpty();
    }

    @Test
    void tagsAndModelAreSearchable() {
        assertThat(ids("q", "jpa")).containsExactly(e2);
        assertThat(ids("q", "claude")).containsExactly(e2);
        assertThat(ids("scope", "prompt", "q", "jpa")).isEmpty();
    }

    @Test
    void fulltextSnippetsMarkHits() {
        var result = search("q", "kafka", "sort", "newest");
        assertThat(ApiTestSupport.<String>list(result, "$.items[?(@.id==" + e5 + ")].promptSnippet").getFirst())
                .contains("[[HL]]kafka[[/HL]]");
        assertThat(ApiTestSupport.<String>list(result, "$.items[?(@.id==" + e6 + ")].responseSnippet").getFirst())
                .contains("[[HL]]kafka[[/HL]]");
        assertThat(value(search(), "$.items[0].promptSnippet")).isNull();
        var promptOnly = search("q", "kafka", "scope", "prompt");
        assertThat(value(promptOnly, "$.items[0].responseSnippet")).isNull();
    }

    @Test
    void fuzzySubstringOrSimilarity() {
        assertThat(ids("mode", "fuzzy", "q", "afka")).containsExactlyInAnyOrder(e1, e5, e6);
        List<Long> ranked = ids("mode", "fuzzy", "q", "kafak", "sort", "relevance");
        assertThat(ranked).contains(e1, e5, e6);
        assertThat(ranked.getLast()).isEqualTo(e6);
        assertThat((String) read(search("mode", "fuzzy", "q", "afka"), "$.items[0].promptSnippet")).contains("[[HL]]");
    }

    @Test
    void exactScoresPromptAboveResponse() {
        var result = search("mode", "exact", "q", "kafka", "sort", "relevance");
        assertThat(ApiTestSupport.<Number>list(result, "$.items[*].score").stream().map(Number::intValue))
                .containsExactly(2, 2, 1);
        assertThat(ids("mode", "exact", "q", "kafka", "sort", "relevance").getLast()).isEqualTo(e6);
    }

    @Test
    void regexScoresAndIsValidatedInJava() {
        var result = search("mode", "regex", "q", "kafka", "sort", "relevance");
        assertThat(ApiTestSupport.<Number>list(result, "$.items[*].score").stream().map(Number::intValue))
                .containsExactly(2, 2, 1);
        var invalid = raw("mode", "regex", "q", "*abc");
        assertThat(invalid).hasStatus(400);
        assertThat((String) read(invalid, "$.detail")).contains("Invalid regular expression");
    }

    /** Review I2: a catastrophic-backtracking regex must not stall the search (or pin DB connections). */
    @Test
    void catastrophicRegexSearchStaysFast() {
        add("evil", "foo foo foobar", "foo ".repeat(400) + "end", null, List.of());
        long start = System.nanoTime();
        var result = search("mode", "regex", "q", "(.*foo){3}bar");
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        assertThat(readLong(result, "$.total")).isEqualTo(1);
        assertThat(tookMs).as("search time ms").isLessThan(3_000);
    }

    @Test
    void zeroWidthRegexDoesNotLoop() throws Exception {
        var result = search("mode", "regex", "q", "z*");
        assertThat(readLong(result, "$.total")).isEqualTo(6);
        assertThat(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .doesNotContain("[[HL]][[/HL]]");
    }

    @Test
    void aPictureInASnippetIsItsWordsNotItsAddress() {
        String sha = "cd".repeat(32);
        long id = add("pictures", "Why is it red? ![Sunset over the sea](/api/attachments/" + sha + "/sunset.png) asks",
                "Dust. ![](/api/attachments/" + sha + "/clip.mp4) ![Ocean waves](</api/attachments/" + sha
                        + "/waves.wav> \"x\")", null, List.of());

        var fulltext = search("q", "sunset");
        assertThat(ids("q", "sunset")).containsExactly(id);
        assertThat((String) read(fulltext, "$.items[0].promptSnippet"))
                .isEqualTo("Why is it red? [[[HL]]Sunset[[/HL]] over the sea] asks");
        // (ts_headline ends a fragment at its last word: here the address, without its ">" and title)
        assertThat((String) read(search("q", "dust"), "$.items[0].responseSnippet"))
                .isEqualTo("[[HL]]Dust[[/HL]]. [video] [Ocean waves]");

        var window = search("mode", "exact", "q", "asks");
        assertThat((String) read(window, "$.items[0].promptSnippet"))
                .isEqualTo("Why is it red? [Sunset over the sea] [[HL]]asks[[/HL]]");
        assertThat((String) read(window, "$.items[0].responseSnippet")).isEqualTo("Dust. [video] [Ocean waves]");
    }

    @Test
    void whatAFullTextSearchFindsInAPicturesWordsIsMarkedAndStaysText() {
        String at = "/api/attachments/" + "0f".repeat(32);
        add("marks", "Look ![<img src=x onerror=alert(1)> red & [kite] <b>kite</b>](" + at + "/k.png \"kite\") now",
                "ok", null, List.of());
        // ts_headline drops the <b> tags and marks "kite" in the title too; the title goes, with its mark
        assertThat((String) read(search("q", "kite"), "$.items[0].promptSnippet")).isEqualTo(
                "Look [<img src=x onerror=alert(1)> red & [[[HL]]kite[[/HL]]]  [[HL]]kite[[/HL]] ] now");
        // a fragment begun in a picture's words
        String words = String.join(" ", java.util.stream.IntStream.range(0, 45).mapToObj(i -> "w" + i).toList());
        add("marks", words + " ![" + words + " calm sea](" + at + "/sunset.png) " + words, "ok", null, List.of());
        assertThat((String) read(search("q", "calm"), "$.items[0].promptSnippet")).isEqualTo(
                words.substring(words.indexOf("w26")) + " [[HL]]calm[[/HL]] sea] " + words.substring(0,
                        words.indexOf(" w18")));
    }

    /** The best of two searches (after one to warm up) whose chats are all on one page. */
    private Duration best(String... params) {
        String[] all = java.util.Arrays.copyOf(params, params.length + 2);
        all[params.length] = "size";
        all[params.length + 1] = "200";
        search(all);
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 2; i++) {
            long start = System.nanoTime();
            search(all);
            best = Math.min(best, System.nanoTime() - start);
        }
        return Duration.ofNanos(best);
    }

    @Test
    void picturesCostAFullTextSearchLittleMoreThanAnExactOne() {
        String at = "/api/attachments/" + "0f".repeat(32);
        // many ordinary pictures in each field, and the review's crafted words: 50 groups of [ ] in each of 200.
        // Both searches read the same chats and count their pictures; only their snippets differ (ts_headline, then
        // the pictures' words in Java, against Java's window).
        for (String[] shape : new String[][] {{"seagull", ("![a kite over the sea](" + at + "/k.png) ").repeat(450)},
                {"osprey", ("![" + "[y]".repeat(50) + "](" + at + ")").repeat(200)}}) {
            for (int chat = 0; chat < 5; chat++) {
                String text = shape[0] + " " + chat + " " + shape[1];
                add("pictures", text, text, null, List.of());
            }
            assertThat(readLong(search("q", shape[0]), "$.total")).isEqualTo(5);
            Duration fullText = best("q", shape[0]);
            Duration exact = best("mode", "exact", "q", shape[0]);
            assertThat(fullText).as("%s: full text %s, exact %s", shape[0], fullText, exact)
                    .isLessThan(exact.multipliedBy(3).dividedBy(2).plusMillis(200));
        }
    }

    @Test
    void nonFulltextSnippetWindow() {
        long deep = add("delta", "short prompt", "x".repeat(2000) + " the needle sits here " + "y".repeat(2000), null,
                List.of());
        var result = search("mode", "exact", "q", "needle");
        assertThat(ids("mode", "exact", "q", "needle")).containsExactly(deep);
        String snippet = read(result, "$.items[0].responseSnippet");
        assertThat(snippet).startsWith("…").endsWith("…").contains("[[HL]]needle[[/HL]]");
        assertThat(snippet.replace("[[HL]]", "").replace("[[/HL]]", "")).hasSize(422);
        assertThat((String) read(result, "$.items[0].promptSnippet")).isEqualTo("short prompt");
    }

    @Test
    void tagAndFieldAliases() {
        assertThat(ids("tag", "spring", "tag", "kafka")).containsExactly(e1);
        assertThat(ids("field", "prompt", "q", "kafka")).containsExactlyInAnyOrder(e1, e5);
    }

    @Test
    void facetsTagLimit() {
        for (int p = 0; p < 6; p++) {
            List<String> tags = new java.util.ArrayList<>();
            for (int t = 0; t < 50; t++) {
                tags.add("t" + p + "-" + t);
            }
            add("tags-ws", "prompt " + p, "r", null, tags);
        }
        assertThat(list(get("/api/prompts/facets"), "$.tags")).hasSize(200);
    }

    @Test
    void fuzzyToleratesTypo() {
        assertThat(ids("mode", "fuzzy", "q", "kafak")).contains(e1, e5, e6).doesNotContain(e2, e3, e4);
    }

    @Test
    void exactIsCaseInsensitiveSubstringWithEscapedWildcards() {
        assertThat(ids("mode", "exact", "q", "100%")).containsExactly(e4);
        assertThat(ids("mode", "exact", "q", "%")).containsExactly(e4);
        assertThat(ids("mode", "exact", "q", "requires_new")).containsExactly(e2);
        assertThat(ids("mode", "exact", "q", "_")).containsExactly(e2);
    }

    @Test
    void regexMatches() {
        assertThat(ids("mode", "regex", "q", "kafka\\s+(retry|consumer)")).containsExactlyInAnyOrder(e1, e5);
    }

    @Test
    void invalidRegexReturns400() {
        var result = raw("mode", "regex", "q", "(unclosed");
        assertThat(result).hasStatus(400);
        assertThat((String) read(result, "$.detail")).containsIgnoringCase("regular expression");
    }

    @Test
    void unknownModeReturns400() {
        assertThat(raw("mode", "magic", "q", "x")).hasStatus(400);
    }

    @Test
    void scopePromptIgnoresResponse() {
        assertThat(ids("scope", "prompt", "q", "kafka")).containsExactlyInAnyOrder(e1, e5);
        assertThat(ids("scope", "response", "q", "kafka")).containsExactlyInAnyOrder(e1, e6);
        assertThat(ids("scope", "prompt", "mode", "exact", "q", "mentions")).isEmpty();
    }

    @Test
    void filtersByWorkspaceModelTagsAll() {
        long alpha = jdbc.sql("select id from workspace where name = 'alpha'").query(Long.class).single();
        assertThat(ids("workspaceId", Long.toString(alpha))).containsExactlyInAnyOrder(e1, e2);
        assertThat(ids("model", "gpt-5.1")).containsExactlyInAnyOrder(e1, e3);
        assertThat(ids("tags", "spring,kafka")).containsExactly(e1);
        assertThat(ids("tags", "spring", "tags", "kafka")).containsExactly(e1);
        assertThat(ids("tags", "spring")).containsExactlyInAnyOrder(e1, e2);
    }

    @Test
    void toDateIsInclusiveOfWholeDay() {
        String today = LocalDate.now().toString();
        assertThat(ids("to", today)).hasSize(6);
        assertThat(ids("from", today, "to", today)).hasSize(6);
        assertThat(ids("to", LocalDate.now().minusDays(1).toString())).isEmpty();
        assertThat(ids("from", LocalDate.now().plusDays(1).toString())).isEmpty();

        jdbc.sql("update prompt_entry set created_at = now() - interval '3 days' where id = ?").param(e1).update();
        assertThat(ids("from", today)).hasSize(5).doesNotContain(e1);
    }

    @Test
    void invalidDateReturns400() {
        assertThat(raw("from", "21/11/2026")).hasStatus(400);
    }

    @Test
    void relevanceRanksPromptHitAboveResponseHit() {
        List<Long> ranked = ids("sort", "relevance", "q", "kafka");
        assertThat(ranked).containsExactlyInAnyOrder(e1, e5, e6);
        assertThat(ranked.getLast()).isEqualTo(e6);
        assertThat(((Number) read(search("sort", "relevance", "q", "kafka"), "$.items[0].score")).doubleValue())
                .isPositive();
    }

    @Test
    void newestAndOldestSort() {
        assertThat(ids("sort", "oldest").getFirst()).isEqualTo(e1);
        assertThat(ids("sort", "newest").getFirst()).isEqualTo(e6);
        assertThat(ids("sort", "newest", "q", "kafka")).containsExactly(e6, e5, e1);
    }

    @Test
    void pagingReportsTotal() {
        var page = search("size", "2", "page", "1");
        assertThat(readLong(page, "$.total")).isEqualTo(6);
        assertThat(readLong(page, "$.page")).isEqualTo(1);
        assertThat(readLong(page, "$.size")).isEqualTo(2);
        assertThat(ids("size", "2", "page", "1")).containsExactly(e4, e3);
        assertThat(readLong(search("size", "1000"), "$.size")).isEqualTo(200);
    }

    @Test
    void fulltextToleratesOperatorCharacters() {
        for (String q : List.of("C++", "a & b | c", "foo:*", "'", "!", "(", "\"dead letter", "-", "^", "\"\"", "<->",
                "\\", "kafka:A", "!!kafka", "-^", "^\"", "%", "_", "a'b\"c")) {
            assertThat(raw("q", q)).as(q).hasStatusOk();
        }
    }

    /** Review finding: 3-byte CJK text made the combined doc_tsv exceed Postgres' 1 MB tsvector limit (500, lost). */
    @Test
    void hugeCjkExchangeIsStoredAndFindable() {
        String prompt = "zebracorn " + cjk(new java.util.Random(42), 200_000);
        String response = cjk(new java.util.Random(7), 400_000);
        var created = postJson("/api/prompts", Map.of("workspace", "cjk", "prompt", prompt, "response", response));
        assertThat(created).hasStatus(201);
        long id = readLong(created, "$.id");
        var got = get("/api/prompts/{id}", id);
        assertThat((String) read(got, "$.prompt")).isEqualTo(prompt);
        assertThat((String) read(got, "$.response")).isEqualTo(response);
        assertThat(ids("q", "zebracorn")).containsExactly(id);
    }

    private static String cjk(java.util.Random random, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(i % 9 == 8 ? '，' : (char) (0x4E00 + random.nextInt(0x8DFF - 0x4E00)));
        }
        return sb.toString();
    }

    @Test
    void storesHugeResponseVerbatimAndSearchable() {
        StringBuilder sb = new StringBuilder("zebracorn opening line\n");
        for (int i = 0; sb.length() < 400_000; i++) {
            sb.append("tok").append(i).append(i % 12 == 0 ? '\n' : ' ');
        }
        String huge = sb.substring(0, 400_000);
        var created = postJson("/api/prompts", Map.of("workspace", "big", "prompt", "dump the logs", "response", huge));
        assertThat(created).hasStatus(201);
        long id = readLong(created, "$.id");

        assertThat((String) read(get("/api/prompts/{id}", id), "$.response")).isEqualTo(huge);
        var found = search("q", "zebracorn");
        assertThat(ids("q", "zebracorn")).containsExactly(id);
        assertThat(readLong(found, "$.items[0].responseLength")).isEqualTo(400_000);
        assertThat((String) read(found, "$.items[0].responsePreview")).endsWith(" …").hasSize(702);
        assertThat(ids("mode", "exact", "q", "zebracorn opening")).containsExactly(id);
    }

    @Test
    void previewsAreReturnedForShortText() {
        var result = search("q", "^@Transactional");
        assertThat((String) read(result, "$.items[0].promptPreview")).isEqualTo("Explain @Transactional propagation in Spring");
        assertThat((String) read(result, "$.items[0].workspace")).isEqualTo("alpha");
        assertThat(list(result, "$.items[0].tags")).containsExactly("spring", "jpa");
    }
}
