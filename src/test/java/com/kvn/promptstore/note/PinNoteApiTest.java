package com.kvn.promptstore.note;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Pin for AI tools, for a note: a project brief, a style guide or a note on how you like answers is offered to the AI
 * tools connected over MCP, to bring into any new session in one pick. Not an edit; again keeps the first time; an
 * edit keeps it; backups keep it.
 */
class PinNoteApiTest extends ApiTestSupport {

    private long note(String title, String content) {
        return readLong(postJson("/api/notes", Map.of("workspace", "shop-api", "notebook", "Project", "title", title,
                "content", content)), "$.id");
    }

    private MvcTestResult pin(long id) {
        return mvc.put().uri("/api/notes/{id}/ai-pinned", id).exchange();
    }

    private MvcTestResult unpin(long id) {
        return mvc.delete().uri("/api/notes/{id}/ai-pinned", id).exchange();
    }

    private Object pinnedAt(long id) {
        return value(get("/api/notes/{id}", id), "$.aiPinnedAt");
    }

    @Test
    void pinningANoteMarksThatNoteAloneAndIsNotAnEdit() {
        long brief = note("Project brief", "Shop API: Java 21 and PostgreSQL 17. Prices are kept in cents.");
        long other = note("Release checklist", "Tag, build, deploy.");
        String updated = read(get("/api/notes/{id}", brief), "$.updatedAt");

        var pinned = pin(brief);
        assertThat(pinned).hasStatusOk();
        assertThat(readLong(pinned, "$.id")).isEqualTo(brief);
        assertThat((String) read(pinned, "$.aiPinnedAt")).isNotNull();
        assertThat(pinnedAt(brief)).isEqualTo(read(pinned, "$.aiPinnedAt"));
        assertThat(pinnedAt(other)).isNull();
        assertThat((String) read(get("/api/notes/{id}", brief), "$.updatedAt")).as("not an edit").isEqualTo(updated);

        List<Object> marks = list(get("/api/notes/search?order=title"), "$.items[*].aiPinnedAt");
        assertThat(marks).hasSize(2);
        assertThat(marks.get(0)).as("the brief, marked in the list").isNotNull();
        assertThat(marks.get(1)).as("the checklist").isNull();
    }

    @Test
    void pinningAgainKeepsTheFirstTimeAndUnpinningTakesItOff() {
        long brief = note("Project brief", "Shop API: Java 21 and PostgreSQL 17.");
        String at = read(pin(brief), "$.aiPinnedAt");
        assertThat((String) read(pin(brief), "$.aiPinnedAt")).isEqualTo(at);

        var unpinned = unpin(brief);
        assertThat(unpinned).hasStatusOk();
        assertThat(readLong(unpinned, "$.id")).isEqualTo(brief);
        assertThat(value(unpinned, "$.aiPinnedAt")).isNull();
        assertThat(pinnedAt(brief)).isNull();
        assertThat(unpin(brief)).as("unpinning again is fine").hasStatusOk();
    }

    @Test
    void aMissingNoteIsNotFoundAndAnEditKeepsThePin() {
        assertThat(pin(999_999)).hasStatus(404);
        assertThat(unpin(999_999)).hasStatus(404);

        long brief = note("Project brief", "Shop API: Java 21.");
        String at = read(pin(brief), "$.aiPinnedAt");
        assertThat(putJson("/api/notes/" + brief, Map.of("title", "Project brief, v2", "content",
                "Shop API: Java 21 and PostgreSQL 17."))).hasStatusOk();
        assertThat(pinnedAt(brief)).as("still pinned, with its new words").isEqualTo(at);
    }

    @Test
    void aBackupKeepsWhatIsPinnedAndARestoreNeverUnpinsANotePinnedHere() throws Exception {
        long brief = note("Project brief", "Shop API: Java 21.");
        long style = note("Style guide", "Short answers, code first.");
        note("Release checklist", "Tag, build, deploy.");
        pin(brief);
        String styleAt = read(pin(style), "$.aiPinnedAt");
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(jdbc.sql("select count(*) from note where ai_pinned_at is not null").query(Long.class).single())
                .isEqualTo(2);
        long restored = noteId("Project brief");
        long restoredStyle = noteId("Style guide");
        long restoredOther = noteId("Release checklist");
        assertThat(pinnedAt(restoredStyle)).as("pinned since then, as the file says").isEqualTo(styleAt);

        pin(restoredOther); // pinned here since that backup
        unpin(restored); // and this one unpinned here: the backup's pin comes back with it
        unpin(restoredStyle);
        String styleHere = read(pin(restoredStyle), "$.aiPinnedAt"); // pinned here again, later than in the file
        importBackup(gz);
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).as("no note twice").isEqualTo(3);
        assertThat(pinnedAt(restoredOther)).as("a note pinned here stays pinned").isNotNull();
        assertThat(pinnedAt(restored)).isNotNull();
        assertThat(pinnedAt(restoredStyle)).as("pinned here: since it was pinned here").isEqualTo(styleHere);
    }

    private long noteId(String title) {
        return jdbc.sql("select id from note where title = ?").param(title).query(Long.class).single();
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
