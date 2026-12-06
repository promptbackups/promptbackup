package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.search.ContentKind;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.search.SearchMode;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.SearchTarget;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.search.TextSearchSql;

/**
 * What's inside a chat, on its card in the list and as a filter: its code blocks (and their languages), the images,
 * videos and audio clips stored with it, and the highlights made in it. People remember a chat by what it held ("the
 * one with the screenshot", "the Python script"), not by its first words.
 */
class ContentsApiTest extends ApiTestSupport {

    private static final String SHOT = "a".repeat(64);
    private static final String CLIP = "b".repeat(64);
    private static final String NOTE = "c".repeat(64);
    private static final String CHART = "D".repeat(64); // the app shows upper-case ids too

    /** Shell first, Go next, YAML twice later, a block without a language, Ruby last. */
    private static final String CODE_ANSWER = """
            Retry with a back-off:

            ```bash
            ./consume --retries 3
            ```

            ```go
            for attempt := 0; attempt < 3; attempt++ { consume() }
            ```

            ```yaml
            retries: 3
            ```

            ```
            plain output
            ```

            ```yml
            backoff: 2s
            ```

            ```ruby
            3.times { consume }
            ```
            """;

    private long chat(String workspace, String prompt, String response) {
        return chat(workspace, prompt, response, null);
    }

    private long chat(String workspace, String prompt, String response, Instant capturedAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "gpt-5");
        body.put("source", "chatgpt");
        if (capturedAt != null) body.put("capturedAt", capturedAt.toString());
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private void highlight(long chatId, String quote, int position) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        assertThat(postJson("/api/prompts/" + chatId + "/highlights", body)).hasStatus(201);
    }

    private MvcTestResult search(String query) {
        MvcTestResult result = get("/api/prompts/search?" + query);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> ids(MvcTestResult result) {
        List<Number> ids = list(result, "$.items[*].id");
        return ids.stream().map(Number::longValue).toList();
    }

    @Test
    void eachResultSaysWhatIsInsideIt() {
        long full = chat("alpha", "Why does this fail? ![error](/api/attachments/" + SHOT + "/error.png)",
                CODE_ANSWER + "\nWatch ![demo](/api/attachments/" + CLIP + "/demo.mp4), listen ![](</api/attachments/"
                        + NOTE + "/note.m4a>) and see ![chart](/api/attachments/" + CHART + ").");
        highlight(full, "Retry with a back-off", 0);
        long plain = chat("alpha", "Where are the logos?",
                "Here: ![logo](https://example.com/logo.png), [the clip](/api/attachments/" + CLIP + "/demo.mp4) and "
                        + "![top](/api/attachments/" + SHOT + "/error.png#top).");

        MvcTestResult result = search("sort=oldest");

        assertThat(ids(result)).containsExactly(full, plain);
        assertThat(readLong(result, "$.items[0].contents.codeBlocks")).isEqualTo(6);
        // most blocks first, then the one that comes first, three at most; unlabelled blocks are code without a language
        assertThat(list(result, "$.items[0].contents.languages")).containsExactly("yaml", "shell", "go");
        assertThat(readLong(result, "$.items[0].contents.images")).isEqualTo(2); // the prompt's screenshot counts too
        assertThat(readLong(result, "$.items[0].contents.videos")).isEqualTo(1);
        assertThat(readLong(result, "$.items[0].contents.audio")).isEqualTo(1);
        assertThat(readLong(result, "$.items[0].contents.highlights")).isEqualTo(1);
        // a picture on the web, a link to a stored file and an address the app does not show inline are not inside
        assertThat(readLong(result, "$.items[1].contents.codeBlocks")).isZero();
        assertThat(list(result, "$.items[1].contents.languages")).isEmpty();
        assertThat(readLong(result, "$.items[1].contents.images")).isZero();
        assertThat(readLong(result, "$.items[1].contents.videos")).isZero();
        assertThat(readLong(result, "$.items[1].contents.audio")).isZero();
        assertThat(readLong(result, "$.items[1].contents.highlights")).isZero();
    }

    @Test
    void containsKeepsTheChatsThatHoldEveryKindAsked() {
        long code = chat("alpha", "A script please", "```bash\necho hi\n```");
        long image = chat("beta", "What is in this picture? ![](/api/attachments/" + SHOT + "/cat.jpg)", "A cat.");
        long video = chat("beta", "Summarise", "![talk](/api/attachments/" + CLIP + "/talk.webm)");
        long audio = chat("beta", "Transcribe ![memo](/api/attachments/" + NOTE + "/memo.mp3)", "Done.");
        long marked = chat("beta", "Remember the deadline", "The deadline is Friday.");
        highlight(marked, "Friday", 16);
        long both = chat("alpha", "Plot it ![data](/api/attachments/" + CHART + "/data.png)",
                "```python\nplot(data)\n```");
        long none = chat("alpha", "Hello", "Hi there.");

        assertThat(ids(search("contains=code"))).containsExactlyInAnyOrder(code, both);
        assertThat(ids(search("contains=image"))).containsExactlyInAnyOrder(image, both);
        assertThat(ids(search("contains=video"))).containsExactly(video);
        assertThat(ids(search("contains=audio"))).containsExactly(audio);
        assertThat(ids(search("contains=highlight"))).containsExactly(marked);
        // every kind asked must be inside: one list, repeated or with commas, any case
        assertThat(ids(search("contains=code&contains=image"))).containsExactly(both);
        assertThat(ids(search("contains=Image,CODE"))).containsExactly(both);
        assertThat(ids(search("contains=images"))).containsExactlyInAnyOrder(image, both); // a plural means the same
        assertThat(readLong(search("contains=code,image"), "$.total")).isEqualTo(1);
        // with the other filters and the search text
        long alpha = readLong(get("/api/prompts/{id}", code), "$.workspaceId");
        assertThat(ids(search("contains=image&workspaceId=" + alpha))).containsExactly(both);
        assertThat(ids(search("contains=image&q=cat"))).containsExactly(image);
        assertThat(ids(search(""))).hasSize(7).contains(none);
    }

    @Test
    void anUnknownKindIsRefusedWithTheKindsThatExist() {
        MvcTestResult result = get("/api/prompts/search?contains=pdf");

        assertThat(result).hasStatus(400);
        assertThat((String) read(result, "$.detail")).contains("pdf").contains("code, image, video, audio or highlight");
    }

    @Test
    void theCalendarCountsOnlyTheChatsThatHoldIt() {
        Instant day = LocalDate.of(2026, 11, 20).atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant();
        chat("alpha", "A script please", "```bash\necho hi\n```", day);
        chat("alpha", "Another script", "```go\nfmt.Println()\n```", day);
        chat("alpha", "Hello", "Hi there.", day);

        MvcTestResult all = get("/api/prompts/calendar?month=2026-11");
        MvcTestResult code = get("/api/prompts/calendar?month=2026-11&contains=code");

        assertThat(readLong(all, "$.total")).isEqualTo(3);
        assertThat(readLong(code, "$.total")).isEqualTo(2);
        assertThat(list(code, "$.days[*].date")).containsExactly("2026-11-20");
    }

    @Test
    void theFiltersCountTheChatsThatHoldEachKind() {
        chat("alpha", "A script please", "```bash\necho hi\n```");
        chat("alpha", "Plot it ![data](/api/attachments/" + CHART + "/data.png) and ![more](/api/attachments/" + SHOT
                + "/more.png)", "```python\nplot(data)\n```");
        long beta = chat("beta", "Transcribe ![memo](/api/attachments/" + NOTE + "/memo.mp3)", "Done, see above.");
        highlight(beta, "Done", 0);
        long alpha = readLong(get("/api/prompts/search?q=script"), "$.items[0].workspaceId");

        MvcTestResult everywhere = get("/api/prompts/facets");
        MvcTestResult inAlpha = get("/api/prompts/facets?workspaceId=" + alpha);

        assertThat(readLong(everywhere, "$.contents.code")).isEqualTo(2);
        assertThat(readLong(everywhere, "$.contents.image")).isEqualTo(1); // chats, not pictures
        assertThat(readLong(everywhere, "$.contents.video")).isZero();
        assertThat(readLong(everywhere, "$.contents.audio")).isEqualTo(1);
        assertThat(readLong(everywhere, "$.contents.highlight")).isEqualTo(1);
        assertThat(readLong(inAlpha, "$.contents.code")).isEqualTo(2);
        assertThat(readLong(inAlpha, "$.contents.image")).isEqualTo(1);
        assertThat(readLong(inAlpha, "$.contents.audio")).isZero();
        assertThat(readLong(inAlpha, "$.contents.highlight")).isZero();
    }

    @Test
    void lookingForPicturesReadsOnlyTheChatsTheTextIndexesPointTo() {
        chat("alpha", "What is in this picture? ![](/api/attachments/" + SHOT + "/cat.jpg)", "A cat.");
        SearchCriteria criteria = new SearchCriteria("", SearchMode.FULLTEXT, SearchScope.ALL, SortOrder.AUTO, null,
                null, null, null, null, 0, 20).withContains(ContentKind.parse(List.of("image")));
        TextSearchSql.Parts parts = TextSearchSql.build(SearchTarget.PROMPTS, criteria, (function, text) -> false);
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));

        String plan = tx.execute(status -> {
            // a one-chat table reads fastest in full: leave the planner only the ways an index answers the condition
            jdbc.sql("set local enable_seqscan = off").update();
            jdbc.sql("set local enable_indexscan = off").update();
            jdbc.sql("set local enable_indexonlyscan = off").update();
            return String.join("\n", jdbc.sql("explain select count(*) from prompt_entry p where " + parts.where())
                    .params(parts.params()).query(String.class).list());
        });

        assertThat(plan).contains("ix_prompt_entry_prompt_trgm").contains("ix_prompt_entry_response_trgm");
    }

    @Test
    void countingMediaForTheFiltersReadsOnlyTheChatsTheTextIndexesPointTo() {
        chat("alpha", "What is in this picture? ![](/api/attachments/" + SHOT + "/cat.jpg)", "A cat.");
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));

        String everywhere = plan(tx, false);
        String oneWorkspace = plan(tx, true);

        assertThat(everywhere).contains("ix_prompt_entry_prompt_trgm").contains("ix_prompt_entry_response_trgm");
        assertThat(oneWorkspace).doesNotContain("Seq Scan"); // the workspace's index or the text indexes
    }

    private String plan(TransactionTemplate tx, boolean oneWorkspace) {
        return tx.execute(status -> {
            jdbc.sql("set local enable_seqscan = off").update();
            jdbc.sql("set local enable_indexscan = off").update();
            jdbc.sql("set local enable_indexonlyscan = off").update();
            var explain = jdbc.sql("explain " + PromptRepository.contentCountsSql(oneWorkspace));
            return String.join("\n", (oneWorkspace ? explain.param("ws", 1L) : explain).query(String.class).list());
        });
    }
}
