package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Pin for AI tools: all the chats of a chat's conversation (or the chat alone, or its session as it reads) are offered
 * to the AI tools connected over MCP, to bring into a new session in one pick. Not an edit; again keeps the first
 * time; a chat saved into a pinned conversation later is pinned too; backups and Recently deleted keep it.
 */
class PinConversationApiTest extends ApiTestSupport {

    private long chat(String prompt, String conversationId, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "research");
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", "chatgpt-export");
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult pin(long id) {
        return mvc.put().uri("/api/prompts/{id}/ai-pinned", id).exchange();
    }

    private MvcTestResult unpin(long id) {
        return mvc.delete().uri("/api/prompts/{id}/ai-pinned", id).exchange();
    }

    private Object pinnedAt(long id) {
        return value(get("/api/prompts/{id}", id), "$.aiPinnedAt");
    }

    @Test
    void pinningAChatPinsItsWholeConversationAndNothingElse() {
        long first = chat("How long should the cache keep an entry?", "c-cache", "2026-12-01T20:00:00Z");
        long second = chat("Should a miss refill the cache?", "c-cache", "2026-12-01T20:05:00Z");
        long other = chat("What should we call the cache?", "c-names", "2026-12-01T09:00:00Z");
        String updated = read(get("/api/prompts/{id}", first), "$.updatedAt");

        var pinned = pin(second);
        assertThat(pinned).hasStatusOk();
        assertThat(readLong(pinned, "$.id")).isEqualTo(second);
        assertThat(readLong(pinned, "$.chats")).isEqualTo(2);
        assertThat((String) read(pinned, "$.aiPinnedAt")).isNotNull();
        assertThat(pinnedAt(first)).isEqualTo(read(pinned, "$.aiPinnedAt"));
        assertThat(pinnedAt(second)).isEqualTo(read(pinned, "$.aiPinnedAt"));
        assertThat(pinnedAt(other)).isNull();
        assertThat((String) read(get("/api/prompts/{id}", first), "$.updatedAt")).as("not an edit").isEqualTo(updated);

        List<Object> marks = list(get("/api/prompts/search?q=cache&sort=oldest"), "$.items[*].aiPinnedAt");
        assertThat(marks).hasSize(3);
        assertThat(marks.get(0)).as("the naming chat").isNull();
        assertThat(marks.get(1)).as("the cache chats, marked in the list").isNotNull();
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", first), "$.aiPinned")).isTrue();
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", other), "$.aiPinned")).isFalse();
    }

    @Test
    void pinningAgainKeepsTheFirstTimeAndUnpinningTakesItAllOff() {
        long first = chat("How long should the cache keep an entry?", "c-cache", "2026-12-01T20:00:00Z");
        long second = chat("Should a miss refill the cache?", "c-cache", "2026-12-01T20:05:00Z");
        String at = read(pin(first), "$.aiPinnedAt");
        assertThat((String) read(pin(second), "$.aiPinnedAt")).isEqualTo(at);

        var unpinned = unpin(first);
        assertThat(unpinned).hasStatusOk();
        assertThat(readLong(unpinned, "$.chats")).isEqualTo(2);
        assertThat(value(unpinned, "$.aiPinnedAt")).isNull();
        assertThat(pinnedAt(first)).isNull();
        assertThat(pinnedAt(second)).isNull();
        assertThat(unpin(first)).as("unpinning again is fine").hasStatusOk();
    }

    @Test
    void aChatOfNoConversationIsPinnedAloneAndAMissingOneIsNotFound() {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "research");
        body.put("prompt", "A question on its own");
        body.put("response", "An answer on its own");
        long alone = readLong(postJson("/api/prompts", body), "$.id");
        long other = chat("Something else", "c-other", "2026-12-01T09:00:00Z");

        assertThat(readLong(pin(alone), "$.chats")).isEqualTo(1);
        assertThat(pinnedAt(other)).isNull();
        assertThat(pin(999_999)).hasStatus(404);
        assertThat(unpin(999_999)).hasStatus(404);
    }

    @Test
    void aChatSavedIntoAPinnedConversationLaterIsPinnedToo() {
        long first = chat("How long should the cache keep an entry?", "c-cache", "2026-12-01T20:00:00Z");
        pin(first);
        long later = chat("And how big may it grow?", "c-cache", "2026-12-02T20:00:00Z");
        long elsewhere = chat("How big may the queue grow?", "c-queue", "2026-12-02T20:00:00Z");

        assertThat(pinnedAt(later)).isNotNull();
        assertThat(pinnedAt(elsewhere)).isNull();
    }

    @Test
    void aBackupKeepsWhatIsPinnedAndARestoreNeverUnpinsAChatPinnedHere() throws Exception {
        long first = chat("How long should the cache keep an entry?", "c-cache", "2026-12-01T20:00:00Z");
        chat("What should we call the cache?", "c-names", "2026-12-01T09:00:00Z");
        pin(first);
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(jdbc.sql("select count(*) from prompt_entry where ai_pinned_at is not null").query(Long.class)
                .single()).isEqualTo(1);
        long restored = jdbc.sql("select id from prompt_entry where conversation_id = 'c-cache'").query(Long.class)
                .single();
        long restoredOther = jdbc.sql("select id from prompt_entry where conversation_id = 'c-names'")
                .query(Long.class).single();

        pin(restoredOther); // pinned here since that backup
        unpin(restored); // and this one unpinned here: the backup's pin comes back with it
        importBackup(gz);
        assertThat(pinnedAt(restoredOther)).as("a chat pinned here stays pinned").isNotNull();
        assertThat(pinnedAt(restored)).isNotNull();
    }

    @Test
    void aPinnedChatDeletedAndBroughtBackIsStillPinned() {
        long first = chat("How long should the cache keep an entry?", "c-cache", "2026-12-01T20:00:00Z");
        String at = read(pin(first), "$.aiPinnedAt");
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(first)))).hasStatusOk();
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(first)))).hasStatusOk();

        assertThat(pinnedAt(first)).as("out of Recently deleted, still pinned").isEqualTo(at);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
