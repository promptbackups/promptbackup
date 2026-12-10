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
 * Naming a question: a short name its user gives one question of a long conversation ("Report of December 1"), shown
 * in place of its first words wherever the questions of its conversation are listed: the outline on one page, the
 * questions of an open chat. Naming is not an edit of the chat, a blank name takes it away, and the name travels with
 * the chat: in backups, and out of Recently deleted and back.
 */
class QuestionNameApiTest extends ApiTestSupport {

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
        return putJson("/api/prompts/" + id + "/question-name", body);
    }

    private String nameOf(long id) {
        return (String) value(get("/api/prompts/{id}", id), "$.questionName");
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
    void aQuestionGetsANameThatEveryListOfItsConversationShows() {
        long[] c = conversation();
        String updated = read(get("/api/prompts/{id}", c[2]), "$.updatedAt");

        var named = name(c[2], "  Contrast agents compared ");
        assertThat(named).hasStatusOk();
        assertThat(readLong(named, "$.id")).isEqualTo(c[2]);
        assertThat((String) read(named, "$.questionName")).isEqualTo("Contrast agents compared");
        assertThat(nameOf(c[2])).isEqualTo("Contrast agents compared");
        assertThat(nameOf(c[1])).isNull();
        assertThat((String) read(get("/api/prompts/{id}", c[2]), "$.updatedAt")).as("not an edit").isEqualTo(updated);
        assertThat((String) read(get("/api/prompts/{id}", c[2]), "$.prompt")).isEqualTo("Which contrast agent?");

        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", c[3]), "$.items[*].questionName");
        assertThat(outlined).containsExactly(null, null, "Contrast agents compared", null);
        List<String> words = list(get("/api/prompts/{id}/conversation/outline", c[3]), "$.items[*].prompt");
        assertThat(words).as("its own words stay, for the filter").contains("Which contrast agent?");
        List<String> read = list(get("/api/prompts/{id}/conversation", c[0]), "$.items[*].questionName");
        assertThat(read).containsExactly(null, null, "Contrast agents compared", null);
        List<String> before = list(get("/api/prompts/{id}/conversation?before=4", c[0]), "$.items[*].questionName");
        assertThat(before).containsExactly(null, null, "Contrast agents compared");
        List<String> listed = list(get("/api/prompts/{id}/thread", c[0]), "$.items[*].questionName");
        assertThat(listed).as("the questions of an open chat").containsExactly(null, null, "Contrast agents compared",
                null);
    }

    @Test
    void aSessionsQuestionsGetNamesToo() {
        long setUp = backup("beta", "Set up the project", null, "2026-12-02T09:00:00Z");
        long tests = backup("beta", "Now add tests", null, "2026-12-02T09:40:00Z");

        assertThat(name(tests, "Testing")).hasStatusOk();
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", setUp), "$.items[*].questionName");
        assertThat(outlined).containsExactly(null, "Testing");
        assertThat(nameOf(tests)).isEqualTo("Testing");
    }

    @Test
    void aNameIsChangedAndABlankNameTakesItAwayAgainAndAgain() {
        long[] c = conversation();
        name(c[1], "Basics");
        String updated = read(get("/api/prompts/{id}", c[1]), "$.updatedAt");

        assertThat((String) read(name(c[1], "Relaxation times"), "$.questionName")).isEqualTo("Relaxation times");
        assertThat(nameOf(c[1])).isEqualTo("Relaxation times");

        var blank = name(c[1], "   ");
        assertThat(blank).hasStatusOk();
        assertThat((String) read(blank, "$.questionName")).isNull();
        assertThat(nameOf(c[1])).isNull();
        assertThat(name(c[1], null)).as("taking it away again is fine").hasStatusOk();
        assertThat(nameOf(c[1])).isNull();
        assertThat((String) read(get("/api/prompts/{id}", c[1]), "$.updatedAt")).as("not an edit").isEqualTo(updated);
    }

    @Test
    void aNameHasAtMost200CharactersAndNeedsAChatThatIsThere() {
        long[] c = conversation();

        var tooLong = name(c[0], "x".repeat(PromptService.MAX_QUESTION_NAME + 1));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("200");
        assertThat(nameOf(c[0])).as("a refused name changes nothing").isNull();
        assertThat(name(c[0], "😀".repeat(PromptService.MAX_QUESTION_NAME))).as("characters as people count them")
                .hasStatusOk();
        assertThat(nameOf(c[0])).isEqualTo("😀".repeat(PromptService.MAX_QUESTION_NAME));
        assertThat(PromptService.MAX_QUESTION_NAME).as("as long as a chapter's name").isEqualTo(PromptService.MAX_CHAPTER);

        assertThat(name(999_999, "Gone")).hasStatus(404);
        assertThat(name(999_999, " ")).hasStatus(404);
    }

    @Test
    void aNameTravelsWithBackupsAndComesBackFromRecentlyDeleted() {
        long[] c = conversation();
        name(c[2], "Contrast agents compared");
        name(c[3], "Safety");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        assertThat(export).hasStatusOk();
        byte[] gz = export.getResponse().getContentAsByteArray();

        // restored into an empty database: the names come back
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(nameOf(idOf("Which contrast agent?"))).isEqualTo("Contrast agents compared");
        assertThat(nameOf(idOf("How does MRI work?"))).isNull();

        // restored over the same chats: a name they lost comes back, one changed since stays as it is now
        long contrast = idOf("Which contrast agent?");
        long safety = idOf("Is gadolinium safe?");
        name(contrast, "");
        name(safety, "Is it safe?");
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(nameOf(contrast)).isEqualTo("Contrast agents compared");
        assertThat(nameOf(safety)).isEqualTo("Is it safe?");

        // deleted, then brought back from Recently deleted
        assertThat(mvc.delete().uri("/api/prompts/{id}", contrast).exchange()).hasStatus(204);
        assertThat(postJson("/api/trash/restore", Map.of("ids", new ArrayList<>(Arrays.asList(contrast)))))
                .hasStatusOk();
        assertThat(nameOf(contrast)).isEqualTo("Contrast agents compared");
    }

    @Test
    void aBackupWithANameTooLongOrBlankIsRestoredWithItCutOrLeftOut() throws Exception {
        long[] c = conversation();
        name(c[1], "Relaxation times");
        name(c[2], "Contrast agents compared");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        String json;
        try (var in = new java.util.zip.GZIPInputStream(
                new java.io.ByteArrayInputStream(export.getResponse().getContentAsByteArray()))) {
            json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String longName = "  " + "x".repeat(PromptService.MAX_QUESTION_NAME) + "yz";
        String edited = json.replace("\"questionName\":\"Relaxation times\"", "\"questionName\":\"" + longName + "\"")
                .replace("\"questionName\":\"Contrast agents compared\"", "\"questionName\":\"   \"");
        assertThat(edited).isNotEqualTo(json);

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        var restored = mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON).content(edited)
                .exchange();
        assertThat(restored).hasStatusOk();
        assertThat(nameOf(idOf("What is T1 and T2?"))).isEqualTo("x".repeat(PromptService.MAX_QUESTION_NAME));
        assertThat(nameOf(idOf("Which contrast agent?"))).isNull();
    }

    private MvcTestResult importBackup(byte[] gz) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange();
    }

    private long idOf(String prompt) {
        return jdbc.sql("select id from prompt_entry where prompt = ?").param(prompt).query(Long.class).single();
    }
}
