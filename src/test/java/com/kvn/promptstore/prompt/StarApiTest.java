package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/** Stars: one click marks an answer to find again, the Starred view and its counts, and stars in backups. */
class StarApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response)),
                "$.id");
    }

    private MvcTestResult star(long id) {
        return mvc.put().uri("/api/prompts/{id}/star", id).exchange();
    }

    private MvcTestResult unstar(long id) {
        return mvc.delete().uri("/api/prompts/{id}/star", id).exchange();
    }

    @Test
    void starringAnAnswerMarksItWithoutCountingAsAnEdit() {
        long id = backup("alpha", "How do I retry kafka?", "Use a DLT.");
        var before = get("/api/prompts/{id}", id);
        assertThat((Object) read(before, "$.starredAt")).isNull();

        var starred = star(id);
        assertThat(starred).hasStatusOk();
        assertThat(readLong(starred, "$.id")).isEqualTo(id);
        String starredAt = read(starred, "$.starredAt");
        assertThat(starredAt).isNotBlank();

        var after = get("/api/prompts/{id}", id);
        assertThat((String) read(after, "$.starredAt")).isEqualTo(starredAt);
        assertThat((String) read(after, "$.updatedAt")).isEqualTo(read(before, "$.updatedAt"));
    }

    @Test
    void starringAgainKeepsTheFirstTimeAndRemovingTwiceIsFine() {
        long id = backup("alpha", "p", "r");
        String first = read(star(id), "$.starredAt");
        assertThat((String) read(star(id), "$.starredAt")).isEqualTo(first);

        assertThat(unstar(id)).hasStatus(204);
        assertThat((Object) read(get("/api/prompts/{id}", id), "$.starredAt")).isNull();
        assertThat(unstar(id)).hasStatus(204);
    }

    @Test
    void anAnswerThatDoesNotExistCannotBeStarred() {
        assertThat(star(999)).hasStatus(404);
        assertThat((String) read(star(999), "$.detail")).contains("#999");
        assertThat(unstar(999)).hasStatus(404);
    }

    @Test
    void searchCanShowOnlyStarredAnswers() {
        long kafka = backup("alpha", "How do I retry kafka?", "Use a DLT.");
        backup("alpha", "kafka partitions", "More partitions, more parallel consumers.");
        long spring = backup("beta", "Spring retry", "Use @Retryable.");
        star(kafka);
        star(spring);

        var starred = get("/api/prompts/search?starred=true");
        assertThat(readLong(starred, "$.total")).isEqualTo(2);
        assertThat((List<Integer>) read(starred, "$.items[*].id")).containsExactlyInAnyOrder((int) kafka, (int) spring);
        assertThat((List<String>) read(starred, "$.items[*].starredAt")).allSatisfy(at -> assertThat(at).isNotBlank());

        long alpha = readLong(get("/api/workspaces"), "$[0].id");
        assertThat(readLong(get("/api/prompts/search?starred=true&workspaceId=" + alpha), "$.total")).isEqualTo(1);
        assertThat(readLong(get("/api/prompts/search?starred=true&q=kafka"), "$.total")).isEqualTo(1);
        assertThat(readLong(get("/api/prompts/search?starred=false"), "$.total")).isEqualTo(3);
        var everything = get("/api/prompts/search");
        assertThat(readLong(everything, "$.total")).isEqualTo(3);
        assertThat((List<Object>) read(everything, "$.items[?(@.starredAt == null)]")).hasSize(1);
    }

    @Test
    void workspacesCountTheirStarredAnswers() {
        long one = backup("alpha", "one", "r");
        long two = backup("alpha", "two", "r");
        backup("beta", "three", "r");
        star(one);
        star(two);

        var list = get("/api/workspaces");
        assertThat(readLong(list, "$[0].starredCount")).isEqualTo(2);
        assertThat(readLong(list, "$[1].starredCount")).isZero();

        unstar(two);
        assertThat(readLong(get("/api/workspaces"), "$[0].starredCount")).isEqualTo(1);
    }

    @Test
    void starsTravelWithBackupsAndAnImportNeverRemovesOne() {
        long kept = backup("alpha", "keep me", "r");
        backup("alpha", "other", "r");
        String starredAt = read(star(kept), "$.starredAt");
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        // into an empty database: the star comes back with its time
        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
        assertThat(importGzip(export)).hasStatusOk();
        var restored = get("/api/prompts/search?starred=true");
        assertThat(readLong(restored, "$.total")).isEqualTo(1);
        assertThat((String) read(restored, "$.items[0].starredAt")).isEqualTo(starredAt);

        // into a database that has both answers, starred differently: the import adds its star and keeps the local one
        long keptNow = readLong(restored, "$.items[0].id");
        long otherNow = readLong(get("/api/prompts/search?q=other"), "$.items[0].id");
        unstar(keptNow);
        star(otherNow);
        assertThat(importGzip(export)).hasStatusOk();
        assertThat((String) read(get("/api/prompts/{id}", keptNow), "$.starredAt")).isEqualTo(starredAt);
        assertThat((Object) read(get("/api/prompts/{id}", otherNow), "$.starredAt")).isNotNull();
    }

    private MvcTestResult importGzip(byte[] body) {
        return mvc.post().uri("/api/backup/import").contentType("application/gzip").content(body).exchange();
    }
}
