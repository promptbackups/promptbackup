package com.kvn.promptstore.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The pinned conversations in an order of one's own: a new pin goes on top, the order is set by naming the
 * conversations (any chat of each) and stays put when a chat is saved into one, it is renamed or read; unpinning and
 * pinning again puts it on top; "newest pin first" puts the list back in the order of the pins; the conversations list
 * shows the pinned ones first in that order; backups and Recently deleted keep it.
 */
class PinOrderApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt, String source, String conversationId, String title, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private long chat(String title, String at) {
        return chat("garden", "About " + title.toLowerCase() + "?", "chatgpt-export", "c-" + title.toLowerCase(),
                title, at);
    }

    private void pin(long id) {
        assertThat(mvc.put().uri("/api/prompts/{id}/pinned", id).exchange()).hasStatusOk();
    }

    private void unpin(long id) {
        assertThat(mvc.delete().uri("/api/prompts/{id}/pinned", id).exchange()).hasStatusOk();
    }

    private MvcTestResult order(Object ids) {
        Map<String, Object> body = new HashMap<>();
        body.put("order", ids);
        return putJson("/api/conversations/pinned/order", body);
    }

    private MvcTestResult newestFirst() {
        return mvc.delete().uri("/api/conversations/pinned/order").exchange();
    }

    /** The pinned conversations' names, in the sidebar's order. */
    private List<String> pinned() {
        return list(get("/api/conversations/pinned"), "$.items[*].title");
    }

    @Test
    void aNewPinGoesOnTopAndPinningAgainMovesNothing() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        long dahlias = chat("Dahlias", "2026-12-01T11:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);
        assertThat(pinned()).as("the newest pin first").containsExactly("Carrots", "Beans", "Apples");

        assertThat(order(List.of(apples))).hasStatusOk();
        assertThat(pinned()).containsExactly("Apples", "Carrots", "Beans");
        pin(beans);
        assertThat(pinned()).as("pinning again moves nothing").containsExactly("Apples", "Carrots", "Beans");
        pin(dahlias);
        assertThat(pinned()).as("a new pin on top of an order of one's own")
                .containsExactly("Dahlias", "Apples", "Carrots", "Beans");
    }

    @Test
    void theOrderNamesConversationsByAnyOfTheirChatsAndTheOnesLeftOutFollow() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long applesLater = chat("garden", "And the pears?", "chatgpt-export", "c-apples", "Apples",
                "2026-12-01T08:10:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);

        var done = order(List.of(applesLater, beans));
        assertThat(done).hasStatusOk();
        assertThat(readLong(done, "$.total")).isEqualTo(3);
        assertThat(pinned()).containsExactly("Apples", "Beans", "Carrots");
        assertThat(order(List.of(carrots, apples, beans))).hasStatusOk();
        assertThat(pinned()).containsExactly("Carrots", "Apples", "Beans");
        assertThat(list(get("/api/conversations/pinned"), "$.items[*].firstId"))
                .containsExactly((int) carrots, (int) apples, (int) beans);
    }

    @Test
    void anOrderThatNamesWhatIsNotPinnedOrTheSameConversationTwiceIsRefused() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long applesLater = chat("garden", "And the pears?", "chatgpt-export", "c-apples", "Apples",
                "2026-12-01T08:10:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        pin(apples);

        assertThat(order(List.of(beans))).as("not pinned (any more)").hasStatus(409);
        assertThat(order(List.of(999_999))).as("no such chat").hasStatus(404);
        assertThat(order(List.of(apples, applesLater))).as("the same conversation twice").hasStatus(400);
        assertThat(order(List.of())).hasStatus(400);
        assertThat(order(null)).hasStatus(400);
        assertThat(order(LongStream.rangeClosed(1, 1001).boxed().toList())).as("too many").hasStatus(400);
        assertThat(pinned()).containsExactly("Apples");
    }

    @Test
    void theOrderStaysPutWhenAChatIsSavedIntoAPinnedConversationItIsRenamedOrRead() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long session = chat("garden", "Plan the beds", "claude-code", null, null, "2026-12-02T08:00:00Z");
        pin(apples);
        pin(beans);
        pin(session);
        order(List.of(apples, beans, session));
        List<Object> before = list(get("/api/conversations/pinned"), "$.items[*].firstId");

        long later = chat("garden", "And the side shoots?", "chatgpt-export", "c-beans", "Beans",
                "2026-12-03T08:00:00Z");
        chat("garden", "Where do the peas go?", "claude-code", null, null, "2026-12-02T08:20:00Z");
        assertThat(putJson("/api/prompts/" + beans + "/conversation-title", Map.of("title", "Broad beans")))
                .hasStatusOk();
        assertThat(get("/api/prompts/{id}/conversation", apples)).hasStatusOk();

        assertThat(list(get("/api/conversations/pinned"), "$.items[*].firstId")).isEqualTo(before);
        assertThat(pinned().get(1)).isEqualTo("Broad beans");
        assertThat(readLong(get("/api/conversations/pinned"), "$.items[2].questions")).as("the session grew")
                .isEqualTo(2);
        assertThat(order(List.of(later, apples))).as("a chat saved later names its conversation too").hasStatusOk();
        assertThat(pinned()).containsExactly("Broad beans", "Apples", null);
    }

    @Test
    void unpinningAndPinningAgainPutsItOnTop() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);
        order(List.of(apples, beans, carrots));

        unpin(carrots);
        assertThat(pinned()).containsExactly("Apples", "Beans");
        assertThat(jdbc.sql("select count(*) from prompt_entry where pinned_at is null and pin_rank is not null")
                .query(Long.class).single()).as("an unpinned chat keeps no place").isZero();
        pin(carrots);
        assertThat(pinned()).containsExactly("Carrots", "Apples", "Beans");
    }

    @Test
    void newestPinFirstPutsTheListBackInTheOrderOfThePins() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        long dahlias = chat("Dahlias", "2026-12-01T11:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);
        order(List.of(apples, beans, carrots));

        var done = newestFirst();
        assertThat(done).hasStatusOk();
        assertThat(readLong(done, "$.total")).isEqualTo(3);
        assertThat(pinned()).containsExactly("Carrots", "Beans", "Apples");
        pin(dahlias);
        assertThat(pinned()).containsExactly("Dahlias", "Carrots", "Beans", "Apples");
        assertThat(newestFirst()).as("again is fine").hasStatusOk();
        assertThat(readLong(newestFirst(), "$.total")).isEqualTo(4);
    }

    @Test
    void pinsFromBeforeThereWasAnOrderFollowThePlacedOnesNewestPinFirst() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        pin(apples);
        pin(beans);
        jdbc.sql("update prompt_entry set pin_rank = null").update(); // pinned before this version
        pin(carrots);
        assertThat(pinned()).containsExactly("Carrots", "Beans", "Apples");

        order(List.of(apples));
        assertThat(pinned()).containsExactly("Apples", "Carrots", "Beans");
    }

    @Test
    void theConversationsListShowsThePinnedOnesFirstInTheSameOrder() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        chat("Dahlias", "2026-12-01T11:00:00Z");
        pin(apples);
        pin(carrots);
        pin(beans);
        order(List.of(carrots, apples, beans));

        assertThat(list(get("/api/conversations"), "$.items[*].title"))
                .containsExactly("Carrots", "Apples", "Beans", "Dahlias");
        assertThat(list(get("/api/conversations?sort=name"), "$.items[*].title"))
                .containsExactly("Carrots", "Apples", "Beans", "Dahlias");
        // what an AI tool reads stays in the order it asked for: the pins are this app's own
        var page = getBean(ConversationService.class).list(null, null, "name", 0, 10, true);
        assertThat(page.items().stream().map(ConversationPage.Item::title).toList())
                .containsExactly("Apples", "Beans", "Carrots", "Dahlias");
    }

    @Test
    void aBackupKeepsTheOrderAndARestoreNeverMovesAPinMadeHere() throws Exception {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);
        order(List.of(beans, apples, carrots));
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(pinned()).as("into an empty database").containsExactly("Beans", "Apples", "Carrots");

        List<Object> ids = list(get("/api/conversations/pinned"), "$.items[*].firstId");
        order(List.of(ids.get(2), ids.get(1), ids.get(0)));
        assertThat(pinned()).containsExactly("Carrots", "Apples", "Beans");
        importBackup(gz);
        assertThat(pinned()).as("the order made here stays").containsExactly("Carrots", "Apples", "Beans");
    }

    @Test
    void aPinnedChatDeletedAndBroughtBackReturnsToItsPlace() {
        long apples = chat("Apples", "2026-12-01T08:00:00Z");
        long beans = chat("Beans", "2026-12-01T09:00:00Z");
        long carrots = chat("Carrots", "2026-12-01T10:00:00Z");
        pin(apples);
        pin(beans);
        pin(carrots);
        order(List.of(apples, beans, carrots));

        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(beans)))).hasStatusOk();
        assertThat(pinned()).containsExactly("Apples", "Carrots");
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(beans)))).hasStatusOk();
        assertThat(pinned()).as("out of Recently deleted, in its place").containsExactly("Apples", "Beans", "Carrots");
    }

    @Test
    void aHundredPinnedConversationsBesideTwentyThousandChatsAreOrderedQuickly() {
        jdbc.sql("insert into workspace(name) values ('big')").update();
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, source, conversation_id, content_hash,
                                         created_at)
                select w.id, 'Question ' || n, 'Answer ' || n, 'chatgpt-export', 'c-' || (n % 2000), 'h' || n,
                       timestamptz '2026-01-01' + n * interval '1 minute'
                from workspace w, generate_series(1, 20000) n where w.name = 'big'""").update();
        List<Long> firsts = jdbc.sql("""
                select min(id) from prompt_entry group by conversation_id order by min(id) limit 100""")
                .query(Long.class).list();
        firsts.forEach(this::pin);
        List<Long> reversed = new ArrayList<>(firsts);
        java.util.Collections.reverse(reversed);
        order(reversed); // warm up

        long start = System.nanoTime();
        assertThat(order(firsts)).hasStatusOk();
        var list = get("/api/conversations/pinned");
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertThat(readLong(list, "$.total")).isEqualTo(100);
        assertThat(list(list, "$.items[*].firstId").stream().map(o -> ((Number) o).longValue()).toList())
                .isEqualTo(firsts);
        assertThat(millis).as("ordering and listing 100 pinned conversations of 10 chats among 20,000: %d ms", millis)
                .isLessThan(3000);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
