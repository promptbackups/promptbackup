package com.kvn.promptstore.backup;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.backup.BackupDocument.NoteRow;
import com.kvn.promptstore.backup.BackupDocument.NotebookRow;
import com.kvn.promptstore.backup.BackupDocument.PromptRow;
import com.kvn.promptstore.backup.BackupDocument.SavedSearchRow;
import com.kvn.promptstore.backup.BackupDocument.HighlightRow;
import com.kvn.promptstore.backup.BackupDocument.TemplateRow;
import com.kvn.promptstore.backup.BackupDocument.WorkspaceRow;
import com.kvn.promptstore.checklist.ChecklistTick;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Raw table access for export and import (timestamps and text are carried over unchanged). */
@Repository
class BackupRepository {

    private static final TypeReference<List<ChecklistTick>> TICKS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    BackupRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A chat's checklist ticks as the column keeps them (JSON), and back: none is null. */
    private List<ChecklistTick> ticks(String column) {
        return column == null ? null : json.readValue(column, TICKS);
    }

    private String ticksJson(List<ChecklistTick> ticks) {
        return ticks == null || ticks.isEmpty() ? null : json.writeValueAsString(ticks);
    }

    List<WorkspaceRow> workspaces() {
        return jdbc.sql("select id, name, description, path, created_at, archived_at, ai_hidden_at, color, list_rank"
                + " from workspace order by id")
                .query((rs, n) -> new WorkspaceRow(rs.getLong("id"), rs.getString("name"), rs.getString("description"),
                        rs.getString("path"), instant(rs, "created_at"), instant(rs, "archived_at"),
                        instant(rs, "ai_hidden_at"), rs.getString("color"), rs.getObject("list_rank", Long.class)))
                .list();
    }

    /** Its colour as it was in the file, unless it has one here: a colour chosen here is never repainted. */
    void colorWorkspace(long id, String color) {
        jdbc.sql("update workspace set color = coalesce(color, ?) where id = ?").param(color).param(id).update();
    }

    /** A workspace this restore made: archived as it was in the file. */
    void archiveWorkspace(long id, Instant at) {
        jdbc.sql("update workspace set archived_at = ? where id = ?").param(Timestamp.from(at)).param(id).update();
    }

    /** Hidden from AI tools as it was in the file; one hidden here already keeps its own time. */
    void hideWorkspaceFromAi(long id, Instant at) {
        jdbc.sql("update workspace set ai_hidden_at = coalesce(ai_hidden_at, ?) where id = ?").param(Timestamp.from(at))
                .param(id).update();
    }

    List<NotebookRow> notebooks() {
        return jdbc.sql("select id, workspace_id, name, created_at, note_order from notebook order by id")
                .query((rs, n) -> new NotebookRow(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("name"),
                        instant(rs, "created_at"), rs.getString("note_order")))
                .list();
    }

    /** Its order of notes as it was in the file, unless it has one here: an order chosen here is never changed. */
    void orderNotebook(long id, String order) {
        jdbc.sql("update notebook set note_order = coalesce(note_order, ?) where id = ?").param(order).param(id)
                .update();
    }

    List<PromptRow> prompts() {
        return jdbc.sql("""
                select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, updated_at,
                       auto_tags, tagged_version, starred_at, conversation_title, chapter, remind_on,
                       case when starred_at is not null then star_rank end as star_rank, set_aside_at, ai_hidden_at,
                       ai_pinned_at, question_name, pinned_at, checklist_ticks::text as checklist_ticks,
                       case when pinned_at is not null then pin_rank end as pin_rank
                from prompt_entry order by id""")
                .query((rs, n) -> new PromptRow(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("prompt"),
                        rs.getString("response"), rs.getString("model"), rs.getString("source"),
                        rs.getString("conversation_id"), tags(rs), instant(rs, "created_at"), instant(rs, "updated_at"),
                        strings(rs, "auto_tags"), rs.getShort("tagged_version"), instant(rs, "starred_at"),
                        rs.getString("conversation_title"), rs.getString("chapter"),
                        rs.getObject("remind_on", java.time.LocalDate.class), rs.getObject("star_rank", Long.class),
                        instant(rs, "set_aside_at"), instant(rs, "ai_hidden_at"), instant(rs, "ai_pinned_at"),
                        rs.getString("question_name"), instant(rs, "pinned_at"),
                        ticks(rs.getString("checklist_ticks")), rs.getObject("pin_rank", Long.class)))
                .list();
    }

    List<NoteRow> notes() {
        return jdbc.sql("""
                select id, workspace_id, notebook_id, title, content, tags, source, model, source_prompt_id,
                       source_prompt, created_at, updated_at, auto_tags, tagged_version, ai_pinned_at
                from note order by id""")
                .query((rs, n) -> {
                    long sourcePromptId = rs.getLong("source_prompt_id");
                    Long sourceId = rs.wasNull() ? null : sourcePromptId;
                    return new NoteRow(rs.getLong("id"), rs.getLong("workspace_id"), rs.getLong("notebook_id"),
                            rs.getString("title"), rs.getString("content"), tags(rs), rs.getString("source"),
                            rs.getString("model"), sourceId, rs.getString("source_prompt"), instant(rs, "created_at"),
                            instant(rs, "updated_at"), strings(rs, "auto_tags"), rs.getShort("tagged_version"),
                            instant(rs, "ai_pinned_at"));
                })
                .list();
    }

    /** A stored file as a backup lists it: its bytes ({@code size} of them) are read a piece at a time. */
    record AttachmentFile(String id, String contentType, String filename, String sourceUrl, Instant createdAt,
            long size) {
    }

    /** Every stored file, oldest first, without its bytes. */
    List<AttachmentFile> attachmentFiles() {
        return jdbc.sql("""
                select sha256, content_type, filename, source_url, created_at, octet_length(data) as size
                from attachment order by created_at, sha256""")
                .query((rs, n) -> new AttachmentFile(rs.getString("sha256"), rs.getString("content_type"),
                        rs.getString("filename"), rs.getString("source_url"), instant(rs, "created_at"),
                        rs.getLong("size")))
                .list();
    }

    void fillWorkspaceDetailsIfMissing(long id, String description, String path) {
        jdbc.sql("""
                update workspace set description = coalesce(nullif(description, ''), ?),
                                     path = coalesce(nullif(path, ''), ?)
                where id = ?""").params(description, path, id).update();
    }

    /** Inserts unless the workspace already holds this exact prompt+response; returns the new id. */
    Optional<Long> insertPrompt(long workspaceId, PromptRow p, String hash) {
        return jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, conversation_id, tags,
                                         content_hash, created_at, updated_at, auto_tags, tagged_version, starred_at,
                                         conversation_title, chapter, remind_on, star_rank, set_aside_at,
                                         ai_hidden_at, ai_pinned_at, question_name, pinned_at, checklist_ticks,
                                         pin_rank)
                values (?, ?, ?, ?, coalesce(?, 'manual'), ?, ?::text[], ?, coalesce(cast(? as timestamptz), now()),
                        coalesce(cast(? as timestamptz), now()), ?::text[], ?, cast(? as timestamptz), ?, ?,
                        cast(? as date), cast(? as bigint), cast(? as timestamptz), cast(? as timestamptz),
                        cast(? as timestamptz), ?, cast(? as timestamptz), cast(? as jsonb), cast(? as bigint))
                on conflict (workspace_id, content_hash) do nothing
                returning id""")
                .params(workspaceId, p.prompt(), p.response() == null ? "" : p.response(), p.model(), p.source(),
                        p.conversationId(), array(p.tags()), hash, odt(p.createdAt()), odt(p.updatedAt()),
                        array(p.autoTags()), p.taggedVersion() == null ? 0 : p.taggedVersion(), odt(p.starredAt()),
                        p.conversationTitle(), p.chapter(), p.remindOn(), p.starRank(), odt(p.setAsideAt()),
                        odt(p.aiHiddenAt()), odt(p.aiPinnedAt()), p.questionName(), odt(p.pinnedAt()),
                        ticksJson(p.checklistTicks()), p.pinRank())
                .query(Long.class).optional();
    }

    /**
     * Imported checklist ticks for a chat that was already here: added when it has none of its own here (ticks made
     * here are never undone), then counted again by the background job.
     */
    void addChecklistTicks(long id, List<ChecklistTick> ticks) {
        jdbc.sql("""
                update prompt_entry set checklist_ticks = cast(? as jsonb), checklist_version = 0
                where id = ? and checklist_ticks is null""").params(ticksJson(ticks), id).update();
    }

    /**
     * An imported pin to the top for a chat that was already here, with its place in the Pinned list: added when it
     * isn't pinned, never taken off or moved.
     */
    void addPinned(long id, Instant pinnedAt, Long pinRank) {
        jdbc.sql("update prompt_entry set pinned_at = ?, pin_rank = ? where id = ? and pinned_at is null")
                .params(odt(pinnedAt), pinRank, id).update();
    }

    /** An imported hiding from AI tools for a chat that was already here: added when it isn't hidden, never shown. */
    void addAiHidden(long id, Instant aiHiddenAt) {
        jdbc.sql("update prompt_entry set ai_hidden_at = ? where id = ? and ai_hidden_at is null")
                .params(odt(aiHiddenAt), id).update();
    }

    /** An imported pin for AI tools for a chat that was already here: added when it isn't pinned, never taken off. */
    void addAiPinned(long id, Instant aiPinnedAt) {
        jdbc.sql("update prompt_entry set ai_pinned_at = ? where id = ? and ai_pinned_at is null")
                .params(odt(aiPinnedAt), id).update();
    }

    /** An imported "set aside" for a question that was already here: added when it isn't set aside, never taken off. */
    void addAside(long id, Instant setAsideAt) {
        jdbc.sql("update prompt_entry set set_aside_at = ? where id = ? and set_aside_at is null")
                .params(odt(setAsideAt), id).update();
    }

    /**
     * An imported star for an answer that was already here: added when it has none, never removed, with its place
     * from the file (or the one the answer had here, when the file has none).
     */
    void addStar(long id, Instant starredAt, Long starRank) {
        jdbc.sql("""
                update prompt_entry set starred_at = ?, star_rank = coalesce(cast(? as bigint), star_rank)
                where id = ? and starred_at is null""")
                .params(odt(starredAt), starRank, id).update();
    }

    /** An imported chapter for a question that was already here: added when none starts there, never renamed. */
    void addChapter(long id, String chapter) {
        jdbc.sql("update prompt_entry set chapter = ? where id = ? and chapter is null").params(chapter, id).update();
    }

    /** An imported name for a question that was already here: added when it has none, never changed. */
    void addQuestionName(long id, String name) {
        jdbc.sql("update prompt_entry set question_name = ? where id = ? and question_name is null").params(name, id)
                .update();
    }

    /** An imported reminder for a chat that was already here: added when it has none, never moved. */
    void addReminder(long id, java.time.LocalDate on) {
        jdbc.sql("update prompt_entry set remind_on = ? where id = ? and remind_on is null").params(on, id).update();
    }

    Optional<Long> findPrompt(long workspaceId, String hash) {
        return jdbc.sql("select id from prompt_entry where workspace_id = ? and content_hash = ?")
                .params(workspaceId, hash).query(Long.class).optional();
    }

    /** The note here with this title and content in this notebook (the first, should there be several). */
    Optional<Long> findNote(long notebookId, String title, String content) {
        return jdbc.sql("select id from note where notebook_id = ? and title = ? and content = ? order by id limit 1")
                .params(notebookId, title, content).query(Long.class).optional();
    }

    /** An imported pin for AI tools for a note that was already here: added when it isn't pinned, never taken off. */
    void addNoteAiPinned(long id, Instant aiPinnedAt) {
        jdbc.sql("update note set ai_pinned_at = ? where id = ? and ai_pinned_at is null")
                .params(odt(aiPinnedAt), id).update();
    }

    void insertNote(long workspaceId, long notebookId, NoteRow n, Long sourcePromptId) {
        jdbc.sql("""
                insert into note(workspace_id, notebook_id, title, content, tags, source, model, source_prompt_id,
                                 source_prompt, created_at, updated_at, auto_tags, tagged_version, ai_pinned_at)
                values (?, ?, ?, ?, ?::text[], coalesce(?, 'manual'), ?, ?, ?, coalesce(cast(? as timestamptz), now()),
                        coalesce(cast(? as timestamptz), now()), ?::text[], ?, cast(? as timestamptz))""")
                .params(workspaceId, notebookId, n.title(), n.content() == null ? "" : n.content(), array(n.tags()),
                        n.source(), n.model(), sourcePromptId, n.sourcePrompt(), odt(n.createdAt()), odt(n.updatedAt()),
                        array(n.autoTags()), n.taggedVersion() == null ? 0 : n.taggedVersion(), odt(n.aiPinnedAt()))
                .update();
    }

    List<TemplateRow> templates() {
        return jdbc.sql("select id, name, body, created_at, updated_at, description, tags, starred_at, use_count, "
                + "last_used_at from prompt_template order by id")
                .query((rs, n) -> new TemplateRow(rs.getLong("id"), rs.getString("name"), rs.getString("body"),
                        instant(rs, "created_at"), instant(rs, "updated_at"), rs.getString("description"),
                        strings(rs, "tags"), instant(rs, "starred_at"), rs.getLong("use_count"),
                        instant(rs, "last_used_at")))
                .list();
    }

    List<HighlightRow> highlights() {
        return jdbc.sql("select id, prompt_id, field, quote, prefix, suffix, position, note, created_at, updated_at, "
                + "kind, outdated_at from highlight order by id")
                .query((rs, n) -> new HighlightRow(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("field"),
                        rs.getString("quote"), rs.getString("prefix"), rs.getString("suffix"), rs.getInt("position"),
                        rs.getString("note"), instant(rs, "created_at"), instant(rs, "updated_at"),
                        rs.getString("kind"), instant(rs, "outdated_at")))
                .list();
    }

    List<SavedSearchRow> savedSearches() {
        return jdbc.sql("""
                select id, name, target, workspace_id, notebook_id, q, mode, scope, sort, model, tags, date_from, date_to,
                       starred, content_kinds, source, created_at
                from saved_search order by id""")
                .query((rs, n) -> new SavedSearchRow(rs.getLong("id"), rs.getString("name"), rs.getString("target"),
                        rs.getObject("workspace_id", Long.class), rs.getObject("notebook_id", Long.class),
                        rs.getString("q"), rs.getString("mode"), rs.getString("scope"), rs.getString("sort"),
                        rs.getString("model"), strings(rs, "tags"), day(rs, "date_from"), day(rs, "date_to"),
                        rs.getBoolean("starred"), strings(rs, "content_kinds"), rs.getString("source"),
                        instant(rs, "created_at")))
                .list();
    }

    private static String day(ResultSet rs, String column) throws SQLException {
        java.time.LocalDate day = rs.getObject(column, java.time.LocalDate.class);
        return day == null ? null : day.toString();
    }

    private static String[] array(List<String> tags) {
        return tags == null ? new String[0] : tags.toArray(String[]::new);
    }

    private static OffsetDateTime odt(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    /** A text array; an empty value in it (SQL NULL, which only SQL typed by hand puts there) is left out. */
    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return array == null ? List.of()
                : Arrays.stream((String[]) array.getArray()).filter(Objects::nonNull).toList();
    }

    private static List<String> tags(ResultSet rs) throws SQLException {
        Array array = rs.getArray("tags");
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
