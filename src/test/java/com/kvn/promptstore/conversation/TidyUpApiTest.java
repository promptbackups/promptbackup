package com.kvn.promptstore.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Tidy up: the short conversations nobody added to for a while (at most N questions, the newest older than M months),
 * the ones worth keeping left out (a starred answer, pinned, pinned for AI tools, a note kept from it, a highlight, a
 * checklist item left to do, a reminder). Nothing is deleted here: the list gives the chats, which go through the usual
 * bulk delete and Undo.
 */
class TidyUpApiTest extends ApiTestSupport {

    /** {@code months} months before now, then {@code hours} hours more (fewer when negative), as an ISO instant. */
    static String ago(int months, int hours) {
        return ZonedDateTime.now(ZoneOffset.UTC).minusMonths(months).minusHours(hours).toInstant().toString();
    }

    private long chat(String workspace, String prompt, String response, String conversationId, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        body.put("source", "chatgpt-export");
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus2xxSuccessful();
        return readLong(saved, "$.id");
    }

    private long chat(String workspace, String prompt, String conversationId, String at) {
        return chat(workspace, prompt, "Answer to " + prompt, conversationId, at);
    }

    private static List<Long> longs(MvcTestResult result, String path) {
        return ApiTestSupport.<List<Number>>read(result, path).stream().map(Number::longValue).toList();
    }

    private MvcTestResult tidy(String query) {
        MvcTestResult found = get("/api/conversations?" + query);
        assertThat(found).hasStatusOk();
        return found;
    }

    @Test
    void itListsTheShortConversationsNothingWasAddedToForMonthsRightAtTheEdges() {
        long edge = chat("a", "Just past the cut-off", "edge", ago(6, 1)); // 1 question, an hour older than 6 months
        long pair = chat("a", "Old pair, first", "pair", ago(6, 3));
        long pairSecond = chat("a", "Old pair, second", "pair", ago(6, 2)); // exactly 2 questions
        long three = chat("a", "Three, first", "three", ago(7, 3));
        chat("a", "Three, second", "three", ago(7, 2));
        chat("a", "Three, third", "three", ago(7, 1)); // one question too many
        chat("a", "Just inside the cut-off", "fresh", ago(6, -1)); // an hour newer than 6 months: still in use
        chat("a", "Revived, first", "revived", ago(12, 0));
        chat("a", "Revived, second", "revived", ago(1, 0)); // added to last month
        long ancient = chat("a", "Two years old", "ancient", ago(24, 0));

        MvcTestResult found = tidy("atMost=2&quietMonths=6");
        assertThat(longs(found, "$.items[*].firstId")).containsExactly(edge, pair, ancient);
        assertThat(readLong(found, "$.total")).isEqualTo(3);
        assertThat(longs(found, "$.items[1].chatIds")).containsExactlyInAnyOrder(pair, pairSecond);
        assertThat(longs(found, "$.items[0].chatIds")).containsExactly(edge);

        assertThat(longs(tidy("atMost=3&quietMonths=6"), "$.items[*].firstId"))
                .containsExactly(edge, pair, three, ancient);
        assertThat(longs(tidy("atMost=1&quietMonths=6"), "$.items[*].firstId")).containsExactly(edge, ancient);
        assertThat(longs(tidy("atMost=5&quietMonths=12"), "$.items[*].firstId")).containsExactly(ancient);
        // one of the two given: the other one's default (at most 2 questions, 6 months)
        assertThat(longs(tidy("atMost=1"), "$.items[*].firstId")).containsExactly(edge, ancient);
        assertThat(longs(tidy("atMost=3"), "$.items[*].firstId")).containsExactly(edge, pair, three, ancient);
        assertThat(longs(tidy("quietMonths=12"), "$.items[*].firstId")).containsExactly(ancient);
        assertThat(longs(tidy("quietMonths=6"), "$.items[*].firstId")).containsExactly(edge, pair, ancient);
        // not tidying: every conversation, and no chat ids
        MvcTestResult all = tidy("size=50");
        assertThat(readLong(all, "$.total")).isEqualTo(6);
        assertThat(list(all, "$.items[*].chatIds")).containsOnlyNulls().hasSize(6);
        // tidying works in any order
        assertThat(longs(tidy("atMost=2&quietMonths=6&sort=started"), "$.items[*].firstId"))
                .containsExactly(edge, pair, ancient);
        assertThat(longs(tidy("atMost=2&quietMonths=6&sort=name"), "$.items[*].firstId"))
                .containsExactly(edge, pair, ancient);
    }

    @Test
    void everythingWorthKeepingLeavesAConversationOut() {
        String old = ago(8, 0);
        long plain = chat("keep", "Plain", "plain", old);
        long ticked = chat("keep", "All done", "- [x] Bought the milk\n", "ticked", old); // nothing left to do
        long starred = chat("keep", "Starred", "starred", old);
        chat("keep", "Starred later, first", "starred2", ago(9, 0));
        long starredSecond = chat("keep", "Starred later, second", "starred2", old);
        long pinned = chat("keep", "Pinned", "pinned", old);
        long aiPinned = chat("keep", "Pinned for AI tools", "aipinned", old);
        long noted = chat("keep", "Kept as a note", "noted", old);
        long marked = chat("keep", "Highlighted", "marked", old);
        chat("keep", "To do", "- [ ] Buy the milk\n", "todo", old);
        long reminded = chat("keep", "Reminder", "reminded", old);

        assertThat(mvc.put().uri("/api/prompts/{id}/star", starred).exchange()).hasStatus2xxSuccessful();
        assertThat(mvc.put().uri("/api/prompts/{id}/star", starredSecond).exchange()).hasStatus2xxSuccessful();
        assertThat(mvc.put().uri("/api/prompts/{id}/pinned", pinned).exchange()).hasStatus2xxSuccessful();
        assertThat(mvc.put().uri("/api/prompts/{id}/ai-pinned", aiPinned).exchange()).hasStatus2xxSuccessful();
        assertThat(postJson("/api/prompts/" + noted + "/promote", Map.of())).hasStatus2xxSuccessful();
        Map<String, Object> mark = new HashMap<>();
        mark.put("field", "response");
        mark.put("quote", "Answer");
        mark.put("prefix", "");
        mark.put("suffix", "");
        mark.put("position", 0);
        assertThat(postJson("/api/prompts/" + marked + "/highlights", mark)).hasStatus(201);
        assertThat(putJson("/api/prompts/" + reminded + "/reminder",
                Map.of("on", LocalDate.now().plusDays(10).toString()))).hasStatus2xxSuccessful();

        MvcTestResult found = tidy("atMost=2&quietMonths=6&size=50");
        assertThat(longs(found, "$.items[*].firstId")).containsExactlyInAnyOrder(plain, ticked);
        assertThat(readLong(found, "$.total")).isEqualTo(2);

        // a star taken away: the conversation can be tidied again
        assertThat(mvc.delete().uri("/api/prompts/{id}/star", starred).exchange()).hasStatus2xxSuccessful();
        assertThat(longs(tidy("atMost=2&quietMonths=6&size=50"), "$.items[*].firstId"))
                .containsExactlyInAnyOrder(plain, ticked, starred);
    }

    @Test
    void itWorksWithAPickedWorkspaceAndTheSearchBox() {
        String old = ago(8, 0);
        long alphaKafka = chat("alpha", "Kafka retry", "a1", old);
        long alphaOther = chat("alpha", "Postgres vacuum", "a2", old);
        long betaKafka = chat("beta", "Kafka lag", "b1", old);
        long alpha = readLong(get("/api/prompts/{id}", alphaKafka), "$.workspaceId");

        assertThat(longs(tidy("atMost=2&quietMonths=6&workspaceId=" + alpha), "$.items[*].firstId"))
                .containsExactlyInAnyOrder(alphaKafka, alphaOther);
        assertThat(longs(tidy("atMost=2&quietMonths=6&q=kafka"), "$.items[*].firstId"))
                .containsExactlyInAnyOrder(alphaKafka, betaKafka);
        assertThat(longs(tidy("atMost=2&quietMonths=6&q=kafka&workspaceId=" + alpha), "$.items[*].firstId"))
                .containsExactly(alphaKafka);
        // Select all takes the same ones
        assertThat(longs(get("/api/conversations/chat-ids?atMost=2&workspaceId=" + alpha), "$.chatIds"))
                .containsExactlyInAnyOrder(alphaKafka, alphaOther);
        assertThat(longs(get("/api/conversations/chat-ids?atMost=2&q=kafka"), "$.chatIds"))
                .containsExactlyInAnyOrder(alphaKafka, betaKafka);
    }

    @Test
    void selectAllTakesWholeConversationsUpToTenThousandChats() {
        long first = chat("many", "first", "seed", ago(1, 0));
        long workspace = readLong(get("/api/prompts/{id}", first), "$.workspaceId");
        // 3,334 old conversations of 3 chats: 10,002 chats, one conversation more than 10,000 chats can hold
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, conversation_id, source,
                                         created_at)
                select :ws, 'Many ' || g, 'Answer ' || g, 'many-' || g, 'm' || (g / 3), 'chatgpt-export',
                       now() - interval '9 months' - make_interval(mins => g)
                from generate_series(0, 10001) g""").param("ws", workspace).update();

        MvcTestResult ids = get("/api/conversations/chat-ids?atMost=3&quietMonths=6");
        assertThat(ids).hasStatusOk();
        assertThat(longs(ids, "$.chatIds")).hasSize(9_999).doesNotHaveDuplicates();
        assertThat(readLong(ids, "$.conversations")).isEqualTo(3_333);
        assertThat(readLong(ids, "$.total")).isEqualTo(3_334);
        // the last used first: the conversation left out is the oldest
        List<Long> taken = longs(ids, "$.chatIds");
        assertThat(jdbc.sql("select count(*) from prompt_entry where conversation_id = 'm3333' and id in (:ids)")
                .param("ids", taken).query(Long.class).single()).isZero();
    }

    @Test
    void theChatsOfEveryConversationFoundComeInOneCallToSelectThemAll() {
        String old = ago(8, 0);
        long a = chat("w", "One", "c1", old);
        long b1 = chat("w", "Two, first", "c2", ago(9, 0));
        long b2 = chat("w", "Two, second", "c2", old);
        chat("w", "Recent", "c3", ago(1, 0));
        long starred = chat("w", "Starred", "c4", old);
        assertThat(mvc.put().uri("/api/prompts/{id}/star", starred).exchange()).hasStatus2xxSuccessful();

        MvcTestResult ids = get("/api/conversations/chat-ids?atMost=2&quietMonths=6");
        assertThat(ids).hasStatusOk();
        assertThat(longs(ids, "$.chatIds")).containsExactlyInAnyOrder(a, b1, b2);
        assertThat(readLong(ids, "$.conversations")).isEqualTo(2);
        assertThat(readLong(ids, "$.total")).isEqualTo(2);
        assertThat(longs(get("/api/conversations/chat-ids?atMost=2&quietMonths=6&q=two"), "$.chatIds"))
                .containsExactlyInAnyOrder(b1, b2);
        // only for tidying: it never hands out every chat
        MvcTestResult refused = get("/api/conversations/chat-ids");
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("atMost").contains("quietMonths");
    }

    @Test
    void deletedTheyWaitInRecentlyDeletedAndUndoBringsThemBack() {
        String old = ago(8, 0);
        chat("w", "One", "c1", old);
        chat("w", "Two, first", "c2", ago(9, 0));
        chat("w", "Two, second", "c2", old);
        List<Long> chats = longs(get("/api/conversations/chat-ids?atMost=2&quietMonths=6"), "$.chatIds");
        assertThat(chats).hasSize(3);

        MvcTestResult deleted = postJson("/api/prompts/bulk-delete", Map.of("ids", chats));
        assertThat(deleted).hasStatusOk();
        assertThat(readLong(deleted, "$.deleted")).isEqualTo(3);
        assertThat(readLong(tidy("atMost=2&quietMonths=6"), "$.total")).isZero();
        assertThat(readLong(get("/api/trash"), "$.total")).isEqualTo(3);

        MvcTestResult restored = postJson("/api/trash/restore", Map.of("ids", chats));
        assertThat(restored).hasStatusOk();
        assertThat(list(restored, "$.restored")).hasSize(3);
        MvcTestResult back = tidy("atMost=2&quietMonths=6");
        assertThat(readLong(back, "$.total")).isEqualTo(2);
        assertThat(ApiTestSupport.<List<Number>>read(back, "$.items[*].questions")).extracting(Number::intValue)
                .containsExactlyInAnyOrder(1, 2);
    }

    @Test
    void valuesOutOfRangeAreRefusedInPlainWords() {
        for (String query : List.of("atMost=0", "atMost=51", "quietMonths=0", "quietMonths=121")) {
            MvcTestResult refused = get("/api/conversations?" + query);
            assertThat(refused).as(query).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).as(query)
                    .containsAnyOf("between 1 and 50 questions", "between 1 and 120 months");
        }
    }

    @Test
    void withTenThousandChatsTidyUpAnswersInUnderASecond() {
        long first = chat("bulk", "first", "seed", ago(1, 0));
        long workspace = readLong(get("/api/prompts/{id}", first), "$.workspaceId");
        // 10,000 chats in 6,000 conversations: the even ones old, a star on every 7th, a reminder on every 11th
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, conversation_id, source,
                                         created_at, starred_at, remind_on)
                select :ws, 'Bulk question ' || g, 'Bulk answer ' || g, 'bulk-' || g, 'c' || (g % 6000),
                       'chatgpt-export',
                       case when (g % 6000) % 2 = 0 then now() - interval '8 months' - make_interval(mins => g)
                            else now() - make_interval(mins => g) end,
                       case when g % 7 = 0 then now() end,
                       case when g % 11 = 0 then current_date + 5 end
                from generate_series(1, 10000) g""").param("ws", workspace).update();
        jdbc.sql("analyze prompt_entry").update();

        long total = readLong(tidy("atMost=2&quietMonths=6"), "$.total");
        assertThat(total).isBetween(1_000L, 3_000L);
        assertThat(best("/api/conversations?atMost=2&quietMonths=6&size=20")).isLessThan(1_000);
        assertThat(best("/api/conversations?atMost=2&quietMonths=6&size=20&page=5&q=bulk")).isLessThan(1_000);
        assertThat(best("/api/conversations/chat-ids?atMost=2&quietMonths=6")).isLessThan(1_000);
        assertThat(readLong(get("/api/conversations/chat-ids?atMost=2&quietMonths=6"), "$.conversations"))
                .isEqualTo(total);
    }

    /** The fastest of three calls after a first one, in milliseconds. */
    private long best(String uri) {
        assertThat(get(uri)).hasStatusOk();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            assertThat(get(uri)).hasStatusOk();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        return best;
    }
}
