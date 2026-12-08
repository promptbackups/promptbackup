package com.kvn.promptstore.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Archive: a workspace taken out of the sidebar's list and put back, nothing in it touched, its chats still found.
 * New work arriving in it (a new chat or note) brings it back by itself.
 */
class WorkspaceArchiveApiTest extends ApiTestSupport {

    private long workspace(String name) {
        return readLong(postJson("/api/workspaces", Map.of("name", name)), "$.id");
    }

    private long chat(String workspace, String prompt) {
        MvcTestResult saved = postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", "a"));
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult archive(long id) {
        return mvc.put().uri("/api/workspaces/{id}/archive", id).exchange();
    }

    private MvcTestResult restore(long id) {
        return mvc.delete().uri("/api/workspaces/{id}/archive", id).exchange();
    }

    private Object archivedAt(long id) {
        return value(get("/api/workspaces/{id}", id), "$.archivedAt");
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
    void archiveSetsWhenAndRestoreClearsIt() {
        long id = workspace("semester-1");
        assertThat(archivedAt(id)).isNull();

        var archived = archive(id);
        assertThat(archived).hasStatusOk();
        assertThat((String) read(archived, "$.name")).isEqualTo("semester-1");
        assertThat((String) read(archived, "$.archivedAt")).isNotBlank();
        assertThat(archivedAt(id)).isEqualTo(read(archived, "$.archivedAt"));

        var restored = restore(id);
        assertThat(restored).hasStatusOk();
        assertThat(value(restored, "$.archivedAt")).isNull();
        assertThat(archivedAt(id)).isNull();
    }

    @Test
    void archivingAgainKeepsTheFirstTimeAndRestoringTwiceIsFine() {
        long id = workspace("w");
        String first = read(archive(id), "$.archivedAt");
        assertThat((String) read(archive(id), "$.archivedAt")).isEqualTo(first);
        assertThat(restore(id)).hasStatusOk();
        assertThat(restore(id)).hasStatusOk();
        assertThat(archivedAt(id)).isNull();
    }

    @Test
    void anUnknownWorkspaceIs404() {
        assertThat(archive(9999)).hasStatus(404);
        assertThat(restore(9999)).hasStatus(404);
    }

    @Test
    void theListSaysWhichAreArchivedAndNothingInsideChanges() {
        long old = workspace("old");
        workspace("new");
        long kept = chat("old", "kept question");
        postJson("/api/prompts/" + kept + "/promote", Map.of());
        archive(old);

        var list = get("/api/workspaces");
        assertThat(list(list, "$[*].name")).containsExactly("new", "old");
        assertThat(list(list, "$[?(@.name == 'old')].archivedAt")).hasSize(1).doesNotContainNull();
        assertThat(list(list, "$[?(@.name == 'new')].archivedAt")).containsExactly((Object) null);
        assertThat(list(list, "$[?(@.name == 'old')].promptCount")).containsExactly(1);
        assertThat(list(list, "$[?(@.name == 'old')].noteCount")).containsExactly(1);
        // its chats are still found where every workspace is searched, and open as before
        assertThat(list(get("/api/prompts/search?q=kept"), "$.items[*].id")).containsExactly((int) kept);
        assertThat(get("/api/prompts/{id}", kept)).hasStatusOk();
    }

    @Test
    void aNewChatSavedToAnArchivedWorkspaceBringsItBack() {
        long id = workspace("course");
        chat("course", "q1");
        archive(id);

        // the same chat sent again is no new chat: it stays archived
        var again = postJson("/api/prompts", Map.of("workspace", "course", "prompt", "q1", "response", "a"));
        assertThat((Boolean) read(again, "$.duplicate")).isTrue();
        assertThat(archivedAt(id)).isNotNull();

        // a new one, as when the course is taught again
        chat("course", "q2");
        assertThat(archivedAt(id)).isNull();
    }

    @Test
    void aNewNoteBringsItBackButChatsMovedInDoNot() {
        long old = workspace("old");
        workspace("today");
        long moving = chat("today", "filed away later");
        archive(old);

        assertThat(postJson("/api/prompts/move", Map.of("ids", List.of(moving), "workspace", "old"))).hasStatusOk();
        assertThat(archivedAt(old)).as("filing chats into an archived workspace keeps it archived").isNotNull();

        assertThat(postJson("/api/notes", Map.of("workspace", "old", "title", "t", "content", "new thought")))
                .hasStatus(201);
        assertThat(archivedAt(old)).isNull();
    }

    @Test
    void aBackupKeepsWhichWorkspacesWereArchived() throws Exception {
        long archived = workspace("archived-one");
        workspace("active-one");
        chat("archived-one", "q");
        String when = read(archive(archived), "$.archivedAt");
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);

        var list = get("/api/workspaces");
        assertThat(list(list, "$[?(@.name == 'archived-one')].archivedAt")).containsExactly(when);
        assertThat(list(list, "$[?(@.name == 'active-one')].archivedAt")).containsExactly((Object) null);
    }

    @Test
    void restoringABackupNeverArchivesAWorkspaceInUse() throws Exception {
        long id = workspace("shared");
        chat("shared", "q");
        archive(id);
        byte[] gz = export();
        restore(id); // taken out of the archive since that backup

        importBackup(gz);
        assertThat(archivedAt(id)).isNull();
    }
}
