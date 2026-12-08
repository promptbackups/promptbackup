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
 * Set aside: a question of a conversation its user marked as a detour (a side question, or one needed only once).
 * Reading the conversation on one page folds it away with its answer, every time; nothing is deleted, and search
 * still finds it. Setting one aside is not an edit of the chat, and the mark travels with it: in backups, and out of
 * Recently deleted and back.
 */
class SetAsideApiTest extends ApiTestSupport {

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

    private MvcTestResult setAside(long id) {
        return mvc.put().uri("/api/prompts/{id}/aside", id).exchange();
    }

    private MvcTestResult bringBack(long id) {
        return mvc.delete().uri("/api/prompts/{id}/aside", id).exchange();
    }

    private String asideOf(long id) {
        return (String) value(get("/api/prompts/{id}", id), "$.setAsideAt");
    }

    /** A conversation of four questions, saved out of time order. */
    private long[] conversation() {
        long third = backup("alpha", "Which contrast agent?", "c1", "2026-12-01T10:20:00Z");
        long first = backup("alpha", "How does MRI work?", "c1", "2026-12-01T10:00:00Z");
        long fourth = backup("alpha", "Is gadolinium safe?", "c1", "2026-12-01T10:30:00Z");
        long second = backup("alpha", "By the way, what does MRI cost?", "c1", "2026-12-01T10:10:00Z");
        return new long[] {first, second, third, fourth};
    }

    @Test
    void aQuestionSetAsideIsMarkedWhereverItsConversationIsRead() {
        long[] c = conversation();
        String updated = read(get("/api/prompts/{id}", c[1]), "$.updatedAt");

        var aside = setAside(c[1]);
        assertThat(aside).hasStatusOk();
        assertThat(readLong(aside, "$.id")).isEqualTo(c[1]);
        String at = read(aside, "$.setAsideAt");
        assertThat(at).isNotBlank();
        assertThat(asideOf(c[1])).isEqualTo(at);
        assertThat(asideOf(c[0])).isNull();
        assertThat((String) read(get("/api/prompts/{id}", c[1]), "$.updatedAt")).as("not an edit").isEqualTo(updated);

        List<String> parts = list(get("/api/prompts/{id}/conversation", c[0]), "$.items[*].setAsideAt");
        assertThat(parts).containsExactly(null, at, null, null);
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", c[3]), "$.items[*].setAsideAt");
        assertThat(outlined).containsExactly(null, at, null, null);
        List<String> before = list(get("/api/prompts/{id}/conversation?before=4", c[0]), "$.items[*].setAsideAt");
        assertThat(before).containsExactly(null, at, null);

        assertThat((String) read(setAside(c[1]), "$.setAsideAt")).as("set aside again: the first time stays")
                .isEqualTo(at);
        assertThat(list(get("/api/prompts/search?q=cost"), "$.items[*].id")).as("search still finds it")
                .containsExactly((int) c[1]);
    }

    @Test
    void aSessionsQuestionIsSetAsideToo() {
        long setUp = backup("beta", "Set up the project", null, "2026-12-02T09:00:00Z");
        long aside = backup("beta", "What does this error mean?", null, "2026-12-02T09:40:00Z");

        String at = read(setAside(aside), "$.setAsideAt");
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", setUp), "$.items[*].setAsideAt");
        assertThat(outlined).containsExactly(null, at);
        List<String> parts = list(get("/api/prompts/{id}/conversation", setUp), "$.items[*].setAsideAt");
        assertThat(parts).containsExactly(null, at);
    }

    @Test
    void aQuestionIsBroughtBackAndBringingItBackAgainIsFine() {
        long[] c = conversation();
        setAside(c[2]);
        String updated = read(get("/api/prompts/{id}", c[2]), "$.updatedAt");

        assertThat(bringBack(c[2])).hasStatus(204);
        assertThat(asideOf(c[2])).isNull();
        assertThat(bringBack(c[2])).hasStatus(204);
        assertThat((String) read(get("/api/prompts/{id}", c[2]), "$.updatedAt")).as("not an edit").isEqualTo(updated);
        List<String> outlined = list(get("/api/prompts/{id}/conversation/outline", c[0]), "$.items[*].setAsideAt");
        assertThat(outlined).containsExactly(null, null, null, null);

        assertThat(setAside(999_999)).hasStatus(404);
        assertThat(bringBack(999_999)).hasStatus(404);
    }

    @Test
    void aQuestionSetAsideStaysSoThroughBackupsAndRecentlyDeleted() {
        long[] c = conversation();
        String cost = read(setAside(c[1]), "$.setAsideAt");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        assertThat(export).hasStatusOk();
        byte[] gz = export.getResponse().getContentAsByteArray();

        // restored into an empty database: set aside again, since the same time
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(importBackup(gz)).hasStatusOk();
        long costId = idOf("By the way, what does MRI cost?");
        assertThat(asideOf(costId)).isEqualTo(cost);
        assertThat(asideOf(idOf("How does MRI work?"))).isNull();

        // restored over the same chats: one brought back since is set aside again, one set aside since stays so
        long mri = idOf("How does MRI work?");
        bringBack(costId);
        String mriAside = read(setAside(mri), "$.setAsideAt");
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(asideOf(costId)).isEqualTo(cost);
        assertThat(asideOf(mri)).isEqualTo(mriAside);

        // deleted, then brought back from Recently deleted
        assertThat(mvc.delete().uri("/api/prompts/{id}", costId).exchange()).hasStatus(204);
        assertThat(postJson("/api/trash/restore", Map.of("ids", new ArrayList<>(Arrays.asList(costId)))))
                .hasStatusOk();
        assertThat(asideOf(costId)).isEqualTo(cost);
    }

    private MvcTestResult importBackup(byte[] gz) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange();
    }

    private long idOf(String prompt) {
        return jdbc.sql("select id from prompt_entry where prompt = ?").param(prompt).query(Long.class).single();
    }
}
