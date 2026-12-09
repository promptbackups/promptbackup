package com.kvn.promptstore.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Hide from AI tools: a workspace whose chats and notes the AI tools connected to PromptBackup can't find or read. The
 * app itself shows it as before, saving to it still works, and backups keep the choice; a restore never lets AI tools
 * read what was hidden. What the AI tools see is in {@code com.kvn.promptstore.mcp.HiddenFromAiToolsTest}.
 */
class HideFromAiApiTest extends ApiTestSupport {

    private long workspace(String name) {
        return readLong(postJson("/api/workspaces", Map.of("name", name)), "$.id");
    }

    private long chat(String workspace, String prompt) {
        MvcTestResult saved = postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", "a"));
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult hide(long id) {
        return mvc.put().uri("/api/workspaces/{id}/ai-hidden", id).exchange();
    }

    private MvcTestResult show(long id) {
        return mvc.delete().uri("/api/workspaces/{id}/ai-hidden", id).exchange();
    }

    private Object hiddenAt(long id) {
        return value(get("/api/workspaces/{id}", id), "$.aiHiddenAt");
    }

    private byte[] export() throws Exception {
        MvcTestResult result = mvc.get().uri("/api/backup/export").exchange();
        assertThat(result).hasStatusOk();
        return result.getResponse().getContentAsByteArray();
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }

    @Test
    void hidingSetsWhenAndShowingClearsIt() {
        long id = workspace("health");
        assertThat(hiddenAt(id)).isNull();

        var hidden = hide(id);
        assertThat(hidden).hasStatusOk();
        assertThat((String) read(hidden, "$.name")).isEqualTo("health");
        assertThat((String) read(hidden, "$.aiHiddenAt")).isNotBlank();
        assertThat(hiddenAt(id)).isEqualTo(read(hidden, "$.aiHiddenAt"));

        var shown = show(id);
        assertThat(shown).hasStatusOk();
        assertThat(value(shown, "$.aiHiddenAt")).isNull();
        assertThat(hiddenAt(id)).isNull();
    }

    @Test
    void hidingAgainKeepsTheFirstTimeAndShowingTwiceIsFine() {
        long id = workspace("health");
        String first = read(hide(id), "$.aiHiddenAt");
        assertThat((String) read(hide(id), "$.aiHiddenAt")).isEqualTo(first);
        assertThat(show(id)).hasStatusOk();
        assertThat(show(id)).hasStatusOk();
        assertThat(hiddenAt(id)).isNull();
    }

    @Test
    void aWorkspaceThatDoesNotExistIsA404() {
        assertThat(hide(9999)).hasStatus(404);
        assertThat(show(9999)).hasStatus(404);
    }

    @Test
    void theListSaysWhichWorkspacesAreHidden() {
        long health = workspace("health");
        workspace("work");
        hide(health);

        var list = get("/api/workspaces");
        assertThat(list(list, "$[?(@.name == 'health')].aiHiddenAt")).hasSize(1).doesNotContainNull();
        assertThat(list(list, "$[?(@.name == 'work')].aiHiddenAt")).containsExactly((Object) null);
    }

    @Test
    void savingToAHiddenWorkspaceWorksAndKeepsItHiddenAndTheAppStillShowsItsChats() {
        long id = workspace("health");
        hide(id);
        chat("health", "Is ibuprofen safe with coffee?");
        assertThat(postJson("/api/notes", Map.of("workspace", "health", "title", "t", "content", "doctor on Monday")))
                .hasStatus(201);

        assertThat(hiddenAt(id)).as("new work arriving keeps it hidden").isNotNull();
        assertThat(readLong(get("/api/prompts/search?q=ibuprofen"), "$.total")).as("the app is not an AI tool")
                .isEqualTo(1);
        assertThat(readLong(get("/api/notes/search?q=doctor"), "$.total")).isEqualTo(1);
    }

    @Test
    void aBackupKeepsWhichWorkspacesWereHidden() throws Exception {
        long health = workspace("health");
        workspace("work");
        chat("health", "q");
        String when = read(hide(health), "$.aiHiddenAt");
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);

        var list = get("/api/workspaces");
        assertThat(list(list, "$[?(@.name == 'health')].aiHiddenAt")).containsExactly(when);
        assertThat(list(list, "$[?(@.name == 'work')].aiHiddenAt")).containsExactly((Object) null);
    }

    @Test
    void restoringABackupNeverLetsAiToolsReadWhatEitherSideHid() throws Exception {
        long health = workspace("health");
        long work = workspace("work");
        chat("health", "q");
        chat("work", "q");
        hide(health);
        byte[] gz = export();

        show(health); // AI tools may read it since that backup; its chats in the backup were hidden
        hide(work);   // and this one was hidden since
        importBackup(gz);

        assertThat(hiddenAt(health)).as("the backup's chats come back hidden").isNotNull();
        assertThat(hiddenAt(work)).as("a restore never shows a hidden workspace").isNotNull();
    }
}
