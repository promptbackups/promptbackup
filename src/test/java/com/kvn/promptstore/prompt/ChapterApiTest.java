package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Chapters: a name its user gives the question where a new topic of a long conversation starts. The questions after
 * it, up to the next chapter, are that chapter's; reading the conversation on one page shows them under it. Naming one
 * is not an edit of the chat, and the name travels with it: in backups, and out of Recently deleted and back.
 */
class ChapterApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String conversationId, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", "chatgpt-import");
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult name(long id, String title) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", title);
        return putJson("/api/prompts/" + id + "/chapter", body);
    }

    private MvcTestResult remove(long id) {
        return mvc.delete().uri("/api/prompts/{id}/chapter", id).exchange();
    }

    private String chapterOf(long id) {
        return (String) value(get("/api/prompts/{id}", id), "$.chapter");
    }

    /** A conversation of four questions, saved out of time order. */
    private long[] conversation() {
        long third = backup("alpha", "Which contrast agent?", "c1", "2026-12-01T10:20:00Z");
        long first = backup("alpha", "How does MRI work?", "c1", "2026-12-01T10:00:00Z");
        long fourth = backup("alpha", "Is gadolinium safe?", "c1", "2026-12-01T10:30:00Z");
        long second = backup("alpha", "What is T1 and T2?", "c1", "2026-12-01T10:10:00Z");
        return new long[] {first, second, third, fourth};
    }

    @Test
    void aChapterStartsAtAQuestionAndReadingTheConversationShowsIt() {
        long[] c = conversation();
        String updated = read(get("/api/prompts/{id}", c[2]), "$.updatedAt");

        var named = name(c[2], "  Contrast agents ");
        assertThat(named).hasStatusOk();
        assertThat(readLong(named, "$.id")).isEqualTo(c[2]);
        assertThat((String) read(named, "$.chapter")).isEqualTo("Contrast agents");
        assertThat(chapterOf(c[2])).isEqualTo("Contrast agents");
        assertThat(chapterOf(c[1])).isNull();
        assertThat((String) read(get("/api/prompts/{id}", c[2]), "$.updatedAt")).as("not an edit").isEqualTo(updated);

        List<String> chapters = list(get("/api/prompts/{id}/conversation", c[0]), "$.items[*].chapter");
        assertThat(chapters).containsExactly(null, null, "Contrast agents", null);
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", c[3]), "$.items[*].chapter");
        assertThat(outlined).containsExactly(null, null, "Contrast agents", null);
        List<String> before = list(get("/api/prompts/{id}/conversation?before=4", c[0]), "$.items[*].chapter");
        assertThat(before).containsExactly(null, null, "Contrast agents");
    }

    @Test
    void aSessionHasChaptersToo() {
        long setUp = backup("beta", "Set up the project", null, "2026-12-02T09:00:00Z");
        long tests = backup("beta", "Now add tests", null, "2026-12-02T09:40:00Z");

        assertThat(name(tests, "Testing")).hasStatusOk();
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", setUp), "$.items[*].chapter");
        assertThat(outlined).containsExactly(null, "Testing");
    }

    @Test
    void aChapterIsRenamedAndRemovedAndRemovingItAgainIsFine() {
        long[] c = conversation();
        name(c[1], "Basics");
        String updated = read(get("/api/prompts/{id}", c[1]), "$.updatedAt");

        assertThat((String) read(name(c[1], "Physics"), "$.chapter")).isEqualTo("Physics");
        assertThat(chapterOf(c[1])).isEqualTo("Physics");

        assertThat(remove(c[1])).hasStatus(204);
        assertThat(chapterOf(c[1])).isNull();
        assertThat(remove(c[1])).hasStatus(204);
        assertThat((String) read(get("/api/prompts/{id}", c[1]), "$.updatedAt")).as("not an edit").isEqualTo(updated);
    }

    @Test
    void aChapterNeedsANameOfAtMost200CharactersAndAChatThatIsThere() {
        long[] c = conversation();

        var blank = name(c[0], "   ");
        assertThat(blank).hasStatus(400);
        assertThat((String) read(blank, "$.detail")).contains("name");
        assertThat(name(c[0], null)).hasStatus(400);
        var tooLong = name(c[0], "x".repeat(PromptService.MAX_CHAPTER + 1));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("200");
        assertThat(chapterOf(c[0])).as("a refused name changes nothing").isNull();
        assertThat(name(c[0], "😀".repeat(PromptService.MAX_CHAPTER))).as("characters as people count them")
                .hasStatusOk();
        assertThat(chapterOf(c[0])).isEqualTo("😀".repeat(PromptService.MAX_CHAPTER));

        assertThat(name(999_999, "Gone")).hasStatus(404);
        assertThat(remove(999_999)).hasStatus(404);
    }

    @Test
    void aChapterTravelsWithBackupsAndComesBackFromRecentlyDeleted() {
        long[] c = conversation();
        name(c[2], "Contrast agents");
        name(c[3], "Safety");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        assertThat(export).hasStatusOk();
        byte[] gz = export.getResponse().getContentAsByteArray();

        // restored into an empty database: the chapters come back
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(chapterOf(idOf("Which contrast agent?"))).isEqualTo("Contrast agents");
        assertThat(chapterOf(idOf("How does MRI work?"))).isNull();

        // restored over the same chats: a chapter they lost comes back, one renamed since stays as it is now
        long contrast = idOf("Which contrast agent?");
        long safety = idOf("Is gadolinium safe?");
        remove(contrast);
        name(safety, "Is it safe?");
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(chapterOf(contrast)).isEqualTo("Contrast agents");
        assertThat(chapterOf(safety)).isEqualTo("Is it safe?");

        // deleted, then brought back from Recently deleted
        assertThat(mvc.delete().uri("/api/prompts/{id}", contrast).exchange()).hasStatus(204);
        assertThat(postJson("/api/trash/restore", Map.of("ids", new ArrayList<>(Arrays.asList(contrast)))))
                .hasStatusOk();
        assertThat(chapterOf(contrast)).isEqualTo("Contrast agents");
    }

    @Test
    void aBackupWithAChapterNameTooLongOrBlankIsRestoredWithItCutOrLeftOut() throws Exception {
        long[] c = conversation();
        name(c[1], "Physics");
        name(c[2], "Contrast agents");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        String json;
        try (var in = new java.util.zip.GZIPInputStream(
                new java.io.ByteArrayInputStream(export.getResponse().getContentAsByteArray()))) {
            json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String longName = "  " + "x".repeat(PromptService.MAX_CHAPTER) + "yz";
        String edited = json.replace("\"chapter\":\"Physics\"", "\"chapter\":\"" + longName + "\"")
                .replace("\"chapter\":\"Contrast agents\"", "\"chapter\":\"   \"");
        assertThat(edited).isNotEqualTo(json);

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        var restored = mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON).content(edited)
                .exchange();
        assertThat(restored).hasStatusOk();
        assertThat(chapterOf(idOf("What is T1 and T2?"))).isEqualTo("x".repeat(PromptService.MAX_CHAPTER));
        assertThat(chapterOf(idOf("Which contrast agent?"))).isNull();
    }

    private MvcTestResult importBackup(byte[] gz) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange();
    }

    private long idOf(String prompt) {
        return jdbc.sql("select id from prompt_entry where prompt = ?").param(prompt).query(Long.class).single();
    }
}
