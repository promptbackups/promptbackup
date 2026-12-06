package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Selecting every chat a search finds, not only the twenty on screen: the page asks for the ids of all of them (up to
 * a limit), in the order of the list, with what it needs to act on them in one go: where each chat is (a move says
 * where they are now) and whether it is starred (a delete keeps the starred ones unless told otherwise). People
 * cleaning up a big history ("everything about the old project, older than June") should not have to go page by page.
 */
class SelectAllApiTest extends ApiTestSupport {

    private static final Instant START = Instant.parse("2026-03-02T09:00:00Z");
    private static final String CODE = "Like this:\n\n```java\nconsumer.poll(Duration.ofSeconds(1));\n```";

    private long chat(String workspace, String prompt, String response, String model, int day, String... tags) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", model);
        body.put("source", "claude-code");
        body.put("tags", List.of(tags));
        body.put("capturedAt", START.plus(day, ChronoUnit.DAYS).toString());
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private void star(long id) {
        assertThat(mvc.put().uri("/api/prompts/{id}/star", id).exchange()).hasStatusOk();
    }

    private long workspaceId(String name) {
        return jdbc.sql("select id from workspace where lower(name) = lower(?)").param(name).query(Long.class).single();
    }

    private MvcTestResult call(String uri, String... params) {
        var request = mvc.get().uri(uri);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    /** The ids of every chat the search finds, as the select-all asks for them. */
    private MvcTestResult matching(String... params) {
        MvcTestResult result = call("/api/prompts/search/ids", params);
        assertThat(result).hasStatusOk();
        return result;
    }

    /** The same search as the list shows it, everything on one page. */
    private MvcTestResult listed(String... params) {
        String[] all = java.util.Arrays.copyOf(params, params.length + 2);
        all[params.length] = "size";
        all[params.length + 1] = "200";
        MvcTestResult result = call("/api/prompts/search", all);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        List<Number> ids = list(result, path);
        return ids.stream().map(Number::longValue).toList();
    }

    /** 30 Kafka chats in alpha (every third starred, every fifth with code, some tagged), 6 others in beta. */
    private void history() {
        for (int i = 0; i < 30; i++) {
            long id = chat("alpha", "Kafka consumer question " + i + (i % 4 == 0 ? " about retries" : ""),
                    i % 5 == 0 ? CODE : "Plain answer " + i, i % 2 == 0 ? "gpt-5" : "claude-opus-5-5", i,
                    i % 6 == 0 ? new String[] {"kafka", "ops"} : new String[] {"kafka"});
            if (i % 3 == 0) {
                star(id);
            }
        }
        for (int i = 0; i < 6; i++) {
            chat("beta", "Spring question " + i + (i == 2 ? " mentions kafka once" : ""), "Answer " + i, "gpt-5", 40 + i);
        }
    }

    @Test
    void theIdsAreEveryChatTheSearchFindsInTheOrderOfTheList() {
        history();
        String alpha = String.valueOf(workspaceId("alpha"));
        List<String[]> searches = List.of(
                new String[] {},
                new String[] {"workspaceId", alpha},
                new String[] {"q", "kafka"},
                new String[] {"q", "kafka", "sort", "oldest"},
                new String[] {"q", "retries", "scope", "prompt"},
                new String[] {"q", "kafka consumer", "mode", "exact"},
                new String[] {"q", "kafak", "mode", "fuzzy"},
                new String[] {"starred", "true"},
                new String[] {"tag", "ops"},
                new String[] {"model", "gpt-5", "workspaceId", alpha},
                new String[] {"contains", "code"},
                new String[] {"from", "2026-03-10", "to", "2026-03-20"});
        for (String[] search : searches) {
            MvcTestResult all = matching(search);
            MvcTestResult page = listed(search);
            assertThat(ids(all, "$.items[*].id")).as(String.join(" ", search))
                    .isNotEmpty()
                    .isEqualTo(ids(page, "$.items[*].id"));
            assertThat(readLong(all, "$.total")).as(String.join(" ", search)).isEqualTo(readLong(page, "$.total"));
        }
        // more than one page of the list: 36 chats, the list shows 20 at a time
        assertThat(ids(matching(), "$.items[*].id")).hasSize(36);
    }

    @Test
    void eachChatSaysWhereItIsAndWhetherItIsStarred() {
        history();
        MvcTestResult all = matching("q", "kafka");
        List<Long> ids = ids(all, "$.items[*].id");
        List<Number> workspaces = list(all, "$.items[*].workspaceId");
        List<Boolean> starred = list(all, "$.items[*].starred");
        for (int i = 0; i < ids.size(); i++) {
            long id = ids.get(i);
            long workspace = jdbc.sql("select workspace_id from prompt_entry where id = ?").param(id)
                    .query(Long.class).single();
            boolean isStarred = jdbc.sql("select starred_at is not null from prompt_entry where id = ?").param(id)
                    .query(Boolean.class).single();
            assertThat(workspaces.get(i).longValue()).isEqualTo(workspace);
            assertThat(starred.get(i)).isEqualTo(isStarred);
        }
        assertThat(starred).contains(true, false);
        assertThat(workspaces.stream().map(Number::longValue).distinct().toList())
                .containsExactlyInAnyOrder(workspaceId("alpha"), workspaceId("beta"));
    }

    @Test
    void theLimitKeepsTheFirstChatsOfTheListAndTheTotalStillCountsThemAll() {
        history();
        List<Long> everything = ids(matching("q", "kafka"), "$.items[*].id");
        MvcTestResult first = matching("q", "kafka", "limit", "7");
        assertThat(ids(first, "$.items[*].id")).isEqualTo(everything.subList(0, 7));
        assertThat(readLong(first, "$.total")).isEqualTo(everything.size());
        // no limit, or one that is not a number of chats, gives them all (up to the most there can be)
        assertThat(ids(matching("q", "kafka", "limit", "0"), "$.items[*].id")).isEqualTo(everything);
        assertThat(ids(matching("q", "kafka", "limit", "-3"), "$.items[*].id")).isEqualTo(everything);
        assertThat(ids(matching("q", "kafka", "limit", "999999"), "$.items[*].id")).isEqualTo(everything);
        assertThat(PromptService.MAX_MATCHING).isEqualTo(10_000);
    }

    @Test
    void theMostThereCanBeIsTenThousandAtATime() {
        chat("bulk", "The first bulk question", "Its answer", "gpt-5", 0);
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select ?, 'Bulk question ' || g, 'Bulk answer ' || g, 'bulk-' || g from generate_series(1, ?) g""")
                .params(workspaceId("bulk"), PromptService.MAX_MATCHING + 4).update();
        MvcTestResult all = matching("workspaceId", String.valueOf(workspaceId("bulk")), "limit", "20000");
        assertThat(readLong(all, "$.total")).isEqualTo(PromptService.MAX_MATCHING + 5);
        assertThat(list(all, "$.items")).hasSize(PromptService.MAX_MATCHING);
    }

    @Test
    void aSearchTheListRefusesIsRefusedHereTooWithTheSameReason() {
        history();
        for (String[] search : List.of(new String[] {"contains", "spreadsheets"}, new String[] {"q", "(", "mode", "regex"},
                new String[] {"from", "yesterday"})) {
            MvcTestResult refused = call("/api/prompts/search/ids", search);
            MvcTestResult listRefused = call("/api/prompts/search", search);
            assertThat(refused).as(String.join(" ", search)).hasStatus(400);
            assertThat(listRefused).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).isEqualTo(read(listRefused, "$.detail"));
        }
    }

    @Test
    void nothingFoundIsAnEmptyList() {
        history();
        MvcTestResult none = matching("q", "no-such-word-anywhere");
        assertThat(readLong(none, "$.total")).isZero();
        assertThat(list(none, "$.items")).isEmpty();
    }
}
