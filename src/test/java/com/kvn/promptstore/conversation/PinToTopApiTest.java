package com.kvn.promptstore.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Pin to top: a conversation its user keeps coming back to (or a session as it reads, or a chat alone) is listed under
 * Pinned in the sidebar, the newest pin first, and comes first among the conversations of the list in any order. All
 * its chats take the pin; not an edit; again keeps the first time; a chat saved into a pinned conversation later is
 * pinned too; backups and Recently deleted keep it.
 */
class PinToTopApiTest extends ApiTestSupport {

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

    private long chat(String prompt, String conversationId, String at) {
        return chat("garden", prompt, "chatgpt-export", conversationId, null, at);
    }

    private MvcTestResult pin(long id) {
        return mvc.put().uri("/api/prompts/{id}/pinned", id).exchange();
    }

    private MvcTestResult unpin(long id) {
        return mvc.delete().uri("/api/prompts/{id}/pinned", id).exchange();
    }

    private Object pinnedAt(long id) {
        return value(get("/api/prompts/{id}", id), "$.pinnedAt");
    }

    private MvcTestResult pinned() {
        return get("/api/conversations/pinned");
    }

    @Test
    void pinningAChatPinsItsWholeConversationAndNothingElse() {
        long first = chat("When should tomatoes be cut back?", "c-tomatoes", "2026-12-01T20:00:00Z");
        long second = chat("And the side shoots?", "c-tomatoes", "2026-12-01T20:05:00Z");
        long other = chat("Which roses flower twice?", "c-roses", "2026-12-01T09:00:00Z");
        String updated = read(get("/api/prompts/{id}", first), "$.updatedAt");

        var done = pin(second);
        assertThat(done).hasStatusOk();
        assertThat(readLong(done, "$.id")).isEqualTo(second);
        assertThat(readLong(done, "$.chats")).isEqualTo(2);
        assertThat((String) read(done, "$.pinnedAt")).isNotNull();
        assertThat(pinnedAt(first)).isEqualTo(read(done, "$.pinnedAt"));
        assertThat(pinnedAt(second)).isEqualTo(read(done, "$.pinnedAt"));
        assertThat(pinnedAt(other)).isNull();
        assertThat((String) read(get("/api/prompts/{id}", first), "$.updatedAt")).as("not an edit").isEqualTo(updated);
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", first), "$.pinned")).isTrue();
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", other), "$.pinned")).isFalse();
        assertThat(value(get("/api/prompts/{id}/conversation", first), "$.aiPinned")).as("not pinned for AI tools")
                .isEqualTo(false);
    }

    @Test
    void pinningAgainKeepsTheFirstTimeAndUnpinningTakesItAllOff() {
        long first = chat("When should tomatoes be cut back?", "c-tomatoes", "2026-12-01T20:00:00Z");
        long second = chat("And the side shoots?", "c-tomatoes", "2026-12-01T20:05:00Z");
        String at = read(pin(first), "$.pinnedAt");
        assertThat((String) read(pin(second), "$.pinnedAt")).isEqualTo(at);

        var done = unpin(first);
        assertThat(done).hasStatusOk();
        assertThat(readLong(done, "$.chats")).isEqualTo(2);
        assertThat(value(done, "$.pinnedAt")).isNull();
        assertThat(pinnedAt(first)).isNull();
        assertThat(pinnedAt(second)).isNull();
        assertThat(unpin(first)).as("unpinning again is fine").hasStatusOk();
        assertThat(list(pinned(), "$.items")).isEmpty();
    }

    @Test
    void aSessionIsPinnedAsItReadsAChatAloneAloneAndAMissingOneIsNotFound() {
        long morning = chat("garden", "Plan the beds", "claude-code", null, null, "2026-12-02T08:00:00Z");
        long later = chat("garden", "Where do the beans go?", "claude-code", null, null, "2026-12-02T08:20:00Z");
        long evening = chat("garden", "Order seeds", "claude-code", null, null, "2026-12-02T19:00:00Z");

        assertThat(readLong(pin(later), "$.chats")).isEqualTo(2);
        assertThat(pinnedAt(morning)).isNotNull();
        assertThat(pinnedAt(evening)).as("another session, hours later").isNull();
        assertThat(pin(999_999)).hasStatus(404);
        assertThat(unpin(999_999)).hasStatus(404);

        // a question asked in the session after it was pinned: the session reads with it, as it does in the list
        chat("garden", "And the peas?", "claude-code", null, null, "2026-12-02T08:40:00Z");
        var list = pinned();
        assertThat(readLong(list, "$.total")).as("not the evening's session").isEqualTo(1);
        assertThat(readLong(list, "$.items[0].firstId")).isEqualTo(morning);
        assertThat(readLong(list, "$.items[0].questions")).isEqualTo(3);
    }

    @Test
    void aChatSavedIntoAPinnedConversationLaterIsPinnedToo() {
        long first = chat("When should tomatoes be cut back?", "c-tomatoes", "2026-12-01T20:00:00Z");
        pin(first);
        long later = chat("And how tall may they grow?", "c-tomatoes", "2026-12-02T20:00:00Z");
        long elsewhere = chat("How tall may the beans grow?", "c-beans", "2026-12-02T20:00:00Z");

        assertThat(pinnedAt(later)).isNotNull();
        assertThat(pinnedAt(elsewhere)).isNull();
        assertThat(readLong(pinned(), "$.items[0].questions")).as("still one pinned conversation, now of 2")
                .isEqualTo(2);
    }

    @Test
    void thePinnedListHasEachPinnedConversationOnceTheNewestPinFirst() {
        long tomatoes = chat("garden", "When should tomatoes be cut back?", "chatgpt-export", "c-tomatoes",
                "Tomatoes", "2026-12-01T20:00:00Z");
        long tomatoesLast = chat("garden", "And the side shoots?", "chatgpt-export", "c-tomatoes", "Tomatoes",
                "2026-12-01T20:05:00Z");
        long session = chat("allotment", "Plan the beds", "claude-code", null, null, "2026-12-02T08:00:00Z");
        chat("allotment", "Where do the beans go?", "claude-code", null, null, "2026-12-02T08:20:00Z");
        chat("garden", "Which roses flower twice?", "chatgpt-export", "c-roses", "Roses", "2026-12-03T09:00:00Z");
        assertThat(readLong(pinned(), "$.total")).isZero();

        pin(tomatoes);
        pin(session);
        var list = pinned();
        assertThat(list).hasStatusOk();
        assertThat(readLong(list, "$.total")).isEqualTo(2);
        assertThat(list(list, "$.items[*].kind")).containsExactly("session", "conversation");
        assertThat(list(list, "$.items[*].workspace")).containsExactly("allotment", "garden");
        assertThat(readLong(list, "$.items[0].firstId")).isEqualTo(session);
        assertThat((String) read(list, "$.items[0].question")).isEqualTo("Plan the beds");
        assertThat(readLong(list, "$.items[0].questions")).isEqualTo(2);
        assertThat((String) read(list, "$.items[1].title")).isEqualTo("Tomatoes");
        assertThat(readLong(list, "$.items[1].firstId")).isEqualTo(tomatoes);
        assertThat(readLong(list, "$.items[1].lastId")).isEqualTo(tomatoesLast);
        assertThat((String) read(list, "$.items[1].pinnedAt")).isEqualTo(read(get("/api/prompts/{id}", tomatoes),
                "$.pinnedAt"));

        unpin(session);
        assertThat(list(pinned(), "$.items[*].firstId")).containsExactly((int) tomatoes);
    }

    @Test
    void theConversationsListShowsThePinnedOnesFirstInEveryOrder() {
        long tomatoes = chat("garden", "When should tomatoes be cut back?", "chatgpt-export", "c-tomatoes",
                "Tomatoes", "2026-12-01T20:00:00Z");
        long apples = chat("garden", "When are apples ripe?", "chatgpt-export", "c-apples", "Apples",
                "2026-12-02T20:00:00Z");
        long roses = chat("garden", "Which roses flower twice?", "chatgpt-export", "c-roses", "Roses",
                "2026-12-03T09:00:00Z");
        chat("garden", "And when to prune them?", "chatgpt-export", "c-roses", "Roses", "2026-12-03T09:10:00Z");
        long ws = readLong(get("/api/prompts/{id}", tomatoes), "$.workspaceId");
        assertThat(list(get("/api/conversations"), "$.items[*].firstId")).as("the last used first")
                .containsExactly((int) roses, (int) apples, (int) tomatoes);

        pin(tomatoes);
        assertThat(list(get("/api/conversations"), "$.items[*].firstId"))
                .containsExactly((int) tomatoes, (int) roses, (int) apples);
        assertThat(list(get("/api/conversations?sort=name"), "$.items[*].title"))
                .containsExactly("Tomatoes", "Apples", "Roses");
        assertThat(list(get("/api/conversations?sort=questions"), "$.items[*].title"))
                .containsExactly("Tomatoes", "Roses", "Apples");
        assertThat(list(get("/api/conversations?sort=started&workspaceId={ws}", ws), "$.items[*].title"))
                .containsExactly("Tomatoes", "Roses", "Apples");
        assertThat(list(get("/api/conversations"), "$.items[*].pinnedAt").getFirst()).isNotNull();
        assertThat(value(get("/api/conversations"), "$.items[1].pinnedAt")).isNull();
        assertThat(list(get("/api/conversations?q=roses"), "$.items[*].title")).as("words still decide")
                .containsExactly("Roses");

        // what an AI tool reads stays in the order it asked for: the pins are this app's own
        var page = getBean(ConversationService.class).list(null, null, null, 0, 10, true);
        assertThat(page.items().stream().map(ConversationPage.Item::title).toList())
                .containsExactly("Roses", "Apples", "Tomatoes");
    }

    @Test
    void aBackupKeepsWhatIsPinnedAndARestoreNeverUnpinsAChatPinnedHere() throws Exception {
        long first = chat("When should tomatoes be cut back?", "c-tomatoes", "2026-12-01T20:00:00Z");
        chat("Which roses flower twice?", "c-roses", "2026-12-01T09:00:00Z");
        pin(first);
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(jdbc.sql("select count(*) from prompt_entry where pinned_at is not null").query(Long.class)
                .single()).isEqualTo(1);
        long restored = jdbc.sql("select id from prompt_entry where conversation_id = 'c-tomatoes'")
                .query(Long.class).single();
        long restoredOther = jdbc.sql("select id from prompt_entry where conversation_id = 'c-roses'")
                .query(Long.class).single();

        pin(restoredOther); // pinned here since that backup
        unpin(restored); // and this one unpinned here: the backup's pin comes back with it
        importBackup(gz);
        assertThat(pinnedAt(restoredOther)).as("a chat pinned here stays pinned").isNotNull();
        assertThat(pinnedAt(restored)).isNotNull();

        unpin(restored);
        String here = read(pin(restored), "$.pinnedAt"); // pinned again here, later than in the backup
        importBackup(gz);
        assertThat(pinnedAt(restored)).as("a restore never moves a pin made here").isEqualTo(here);
    }

    @Test
    void aPinnedChatDeletedAndBroughtBackIsStillPinned() {
        long first = chat("When should tomatoes be cut back?", "c-tomatoes", "2026-12-01T20:00:00Z");
        String at = read(pin(first), "$.pinnedAt");
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(first)))).hasStatusOk();
        assertThat(list(pinned(), "$.items")).as("a deleted chat is not listed").isEmpty();
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(first)))).hasStatusOk();

        assertThat(pinnedAt(first)).as("out of Recently deleted, still pinned").isEqualTo(at);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
