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
 * Hide a conversation from AI tools: all the chats of a chat's conversation (or the chat alone, or its session as it
 * reads) are left out of what the AI tools connected over MCP find and read; the app shows them as always. Not an
 * edit; again keeps the first time; a chat saved into a hidden conversation later is hidden too; backups keep it.
 */
class HideConversationApiTest extends ApiTestSupport {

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

    private MvcTestResult hide(long id) {
        return mvc.put().uri("/api/prompts/{id}/ai-hidden", id).exchange();
    }

    private MvcTestResult show(long id) {
        return mvc.delete().uri("/api/prompts/{id}/ai-hidden", id).exchange();
    }

    private Object hiddenAt(long id) {
        return value(get("/api/prompts/{id}", id), "$.aiHiddenAt");
    }

    @Test
    void hidingAChatHidesItsWholeConversationAndNothingElse() {
        long first = chat("Why is there inflation in my game?", "c-game", "2026-12-01T20:00:00Z");
        long second = chat("How do I sell swords?", "c-game", "2026-12-01T20:05:00Z");
        long other = chat("How does inflation change wages?", "c-econ", "2026-12-01T09:00:00Z");
        String updated = read(get("/api/prompts/{id}", first), "$.updatedAt");

        var hidden = hide(second);
        assertThat(hidden).hasStatusOk();
        assertThat(readLong(hidden, "$.id")).isEqualTo(second);
        assertThat(readLong(hidden, "$.chats")).isEqualTo(2);
        assertThat((String) read(hidden, "$.aiHiddenAt")).isNotNull();
        assertThat(hiddenAt(first)).isEqualTo(read(hidden, "$.aiHiddenAt"));
        assertThat(hiddenAt(second)).isEqualTo(read(hidden, "$.aiHiddenAt"));
        assertThat(hiddenAt(other)).isNull();
        assertThat((String) read(get("/api/prompts/{id}", first), "$.updatedAt")).as("not an edit").isEqualTo(updated);

        List<Object> marks = list(get("/api/prompts/search?q=inflation&sort=oldest"), "$.items[*].aiHiddenAt");
        assertThat(marks).hasSize(2);
        assertThat(marks.get(0)).as("the economics chat").isNull();
        assertThat(marks.get(1)).as("the game chat, marked in the list").isNotNull();
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", first), "$.aiHidden")).isTrue();
        assertThat((Boolean) read(get("/api/prompts/{id}/conversation", other), "$.aiHidden")).isFalse();
    }

    @Test
    void hidingAgainKeepsTheFirstTimeAndShowingAgainShowsItAll() {
        long first = chat("Why is there inflation in my game?", "c-game", "2026-12-01T20:00:00Z");
        long second = chat("How do I sell swords?", "c-game", "2026-12-01T20:05:00Z");
        String at = read(hide(first), "$.aiHiddenAt");
        assertThat((String) read(hide(second), "$.aiHiddenAt")).isEqualTo(at);

        var shown = show(first);
        assertThat(shown).hasStatusOk();
        assertThat(readLong(shown, "$.chats")).isEqualTo(2);
        assertThat(value(shown, "$.aiHiddenAt")).isNull();
        assertThat(hiddenAt(first)).isNull();
        assertThat(hiddenAt(second)).isNull();
        assertThat(show(first)).as("showing again is fine").hasStatusOk();
    }

    @Test
    void aChatOfNoConversationIsHiddenAloneAndAMissingOneIsNotFound() {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "research");
        body.put("prompt", "A question on its own");
        body.put("response", "An answer on its own");
        long alone = readLong(postJson("/api/prompts", body), "$.id");
        long other = chat("Something else", "c-other", "2026-12-01T09:00:00Z");

        assertThat(readLong(hide(alone), "$.chats")).isEqualTo(1);
        assertThat(hiddenAt(other)).isNull();
        assertThat(hide(999_999)).hasStatus(404);
        assertThat(show(999_999)).hasStatus(404);
    }

    @Test
    void aChatSavedIntoAHiddenConversationLaterIsHiddenToo() {
        long first = chat("Why is there inflation in my game?", "c-game", "2026-12-01T20:00:00Z");
        hide(first);
        long later = chat("Should I hoard potions?", "c-game", "2026-12-02T20:00:00Z");
        long elsewhere = chat("Should I hoard gold?", "c-elsewhere", "2026-12-02T20:00:00Z");

        assertThat(hiddenAt(later)).isNotNull();
        assertThat(hiddenAt(elsewhere)).isNull();
    }

    @Test
    void aBackupKeepsWhatIsHiddenAndARestoreNeverShowsAChatHiddenHere() throws Exception {
        long first = chat("Why is there inflation in my game?", "c-game", "2026-12-01T20:00:00Z");
        chat("How does inflation change wages?", "c-econ", "2026-12-01T09:00:00Z");
        hide(first);
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(jdbc.sql("select count(*) from prompt_entry where ai_hidden_at is not null").query(Long.class)
                .single()).isEqualTo(1);
        long restored = jdbc.sql("select id from prompt_entry where conversation_id = 'c-game'").query(Long.class)
                .single();
        long restoredOther = jdbc.sql("select id from prompt_entry where conversation_id = 'c-econ'")
                .query(Long.class).single();

        hide(restoredOther); // hidden here since that backup
        show(restored); // and this one shown here: the backup's hiding comes back with it
        importBackup(gz);
        assertThat(hiddenAt(restoredOther)).as("a chat hidden here stays hidden").isNotNull();
        assertThat(hiddenAt(restored)).isNotNull();
    }

    @Test
    void aHiddenChatDeletedAndBroughtBackIsStillHidden() {
        long first = chat("Why is there inflation in my game?", "c-game", "2026-12-01T20:00:00Z");
        String at = read(hide(first), "$.aiHiddenAt");
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(first)))).hasStatusOk();
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(first)))).hasStatusOk();

        assertThat(hiddenAt(first)).as("out of Recently deleted, still hidden").isEqualTo(at);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
