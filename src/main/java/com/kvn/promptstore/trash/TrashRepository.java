package com.kvn.promptstore.trash;

import static java.util.stream.Collectors.joining;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.prompt.StarOrder;
import com.kvn.promptstore.support.Text;

/**
 * The bin of deleted chats ({@code deleted_chat}). Moving a chat in deletes it from {@code prompt_entry} and keeps it
 * here in the same statement; restoring takes it out and puts it back under its own id.
 */
@Repository
class TrashRepository {

    /**
     * The chat's columns kept in {@code deleted_chat.chat}: every column of {@code prompt_entry} but the id, the
     * workspace, the two texts (columns of their own) and the generated search vectors. A new column of
     * {@code prompt_entry} must be named here, or a deleted chat would come back without it (a test checks).
     */
    static final List<String> CHAT_COLUMNS = List.of("model", "source", "conversation_id", "tags", "content_hash",
            "created_at", "updated_at", "auto_tags", "tagged_version", "starred_at", "star_rank", "code_version",
            "secret_version",
            "conversation_title", "chapter", "remind_on", "set_aside_at", "ai_hidden_at", "ai_pinned_at",
            "question_name", "pinned_at", "checklist_items", "checklist_open", "checklist_ticks", "checklist_version",
            "pin_rank", "sync_id", "sync_made", "import_parts");

    /**
     * Deletes the chats and keeps them in the bin, with their highlights and the notes made from them, in one
     * statement: a second delete of the same chat at the same time waits for this one and then finds nothing. The
     * statement still sees the highlights and note links that deleting the chat takes away.
     */
    private static final String MOVE_IN = """
            with moved as (delete from prompt_entry where id = any(?::bigint[]) returning *)
            insert into deleted_chat (id, workspace_id, workspace, prompt, response, chat, highlights, note_ids)
            select m.id, m.workspace_id, w.name, m.prompt, m.response, jsonb_build_object(%s),
                   coalesce((select jsonb_agg(to_jsonb(h) - 'prompt_id' order by h.id)
                             from highlight h where h.prompt_id = m.id), '[]'::jsonb),
                   coalesce((select array_agg(n.id order by n.id) from note n where n.source_prompt_id = m.id),
                            '{}'::bigint[])
            from moved m join workspace w on w.id = m.workspace_id""".formatted(
            CHAT_COLUMNS.stream().map(c -> "'" + c + "', m." + c).collect(joining(", ")));

    /** Puts a chat back under its own id; nothing when the same chat (or that id) is there already. */
    private static final String PUT_BACK = """
            insert into prompt_entry (id, workspace_id, prompt, response, %s)
            overriding system value
            select :id, :ws, :prompt, :response, %s
            from jsonb_populate_record(null::prompt_entry, cast(:chat as jsonb)) c
            on conflict do nothing""".formatted(String.join(", ", CHAT_COLUMNS),
            CHAT_COLUMNS.stream().map(TrashRepository::putBackValue).collect(joining(", ")));

    /** A column as it goes back; chats deleted before sync have nothing kept for its two. */
    private static String putBackValue(String column) {
        return switch (column) {
            // a newer copy that sync made may hold the chat's sync id by now: the one coming back gets a new one
            case "sync_id" -> "case when c.sync_id is null or exists (select 1 from prompt_entry x "
                    + "where x.sync_id = c.sync_id) then gen_random_uuid() else c.sync_id end";
            case "sync_made" -> "coalesce(c.sync_made, false)";
            default -> "c." + column;
        };
    }

    private static final String FROM = " from deleted_chat d left join workspace w on w.id = d.workspace_id where true";

    private final JdbcClient jdbc;

    TrashRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A chat taken out of the bin to be put back. */
    record Deleted(long id, Long workspaceId, String workspace, String prompt, String response, String chat,
            String contentHash, Instant starredAt, Long starRank, String highlights, List<Long> noteIds,
            boolean syncMade) {
    }

    int moveIn(List<Long> ids) {
        return jdbc.sql(MOVE_IN).param(ids.toArray(Long[]::new)).update();
    }

    /** Takes the chats out of the bin; one that another restore took a moment ago is not among them. */
    List<Deleted> takeOut(List<Long> ids) {
        return jdbc.sql("""
                delete from deleted_chat where id = any(?::bigint[])
                returning id, workspace_id, workspace, prompt, response, chat::text as chat,
                          chat->>'content_hash' as content_hash, (chat->>'starred_at')::timestamptz as starred_at,
                          (chat->>'star_rank')::bigint as star_rank, highlights::text as highlights, note_ids,
                          coalesce((chat->>'sync_made')::boolean, false) as sync_made""")
                .param(ids.toArray(Long[]::new)).query(TrashRepository::deleted).list();
    }

    boolean putBack(Deleted chat, long workspaceId) {
        return jdbc.sql(PUT_BACK).param("id", chat.id()).param("ws", workspaceId).param("prompt", chat.prompt())
                .param("response", chat.response()).param("chat", chat.chat()).update() == 1;
    }

    Optional<Long> sameChat(long workspaceId, String contentHash) {
        return jdbc.sql("select id from prompt_entry where workspace_id = ? and content_hash = ?")
                .params(workspaceId, contentHash).query(Long.class).optional();
    }

    /** See {@link TrashService#keepAsSavedHere}. */
    void keepAsSavedHere(long promptId) {
        jdbc.sql("update prompt_entry set sync_made = false, sync_id = gen_random_uuid() where id = ? and sync_made")
                .param(promptId).update();
    }

    /**
     * Stars the chat when it isn't starred yet (the first star's time stays), at the place the deleted chat had in the
     * Starred list (else the one this chat had, else on top, as a new star).
     */
    void star(long promptId, Instant starredAt, Long starRank) {
        jdbc.sql("""
                update prompt_entry
                set star_rank = case when starred_at is null then coalesce(cast(? as bigint), star_rank, %s)
                                     else star_rank end,
                    starred_at = coalesce(starred_at, ?)
                where id = ?""".formatted(StarOrder.NEW_PLACE))
                .params(starRank, OffsetDateTime.ofInstant(starredAt, ZoneOffset.UTC), promptId).update();
    }

    /**
     * Puts the highlights back on the chat with their own ids and times (and whether each still holds), leaving out one
     * the chat has already (the same passage at the same place) and any beyond {@code max} highlights on one chat.
     */
    void putBackHighlights(long promptId, String highlights, int max) {
        jdbc.sql("""
                insert into highlight (id, prompt_id, field, quote, prefix, suffix, position, note, kind, outdated_at,
                                       created_at, updated_at)
                overriding system value
                select h.id, :prompt, h.field, h.quote, h.prefix, h.suffix, h.position, h.note, h.kind, h.outdated_at,
                       h.created_at, h.updated_at
                from jsonb_populate_recordset(null::highlight, cast(:highlights as jsonb)) h
                where not exists (select 1 from highlight x where x.prompt_id = :prompt and x.field = h.field
                                  and x.position = h.position and x.quote = h.quote)
                order by h.id
                limit greatest(0, :max - (select count(*) from highlight where prompt_id = :prompt))
                on conflict do nothing""")
                .param("prompt", promptId).param("highlights", highlights).param("max", max).update();
    }

    /** The background jobs read these chats' code blocks and keys again (their findings went with the delete). */
    void readAgainLater(List<Long> ids) {
        if (!ids.isEmpty()) {
            jdbc.sql("update prompt_entry set code_version = 0, secret_version = 0 where id = any(?::bigint[])")
                    .param(ids.toArray(Long[]::new)).update();
        }
    }

    /** Notes made from the chat point at it again, unless they were pointed elsewhere meanwhile. */
    void linkNotes(long promptId, List<Long> noteIds) {
        if (!noteIds.isEmpty()) {
            jdbc.sql("update note set source_prompt_id = ? where id = any(?::bigint[]) and source_prompt_id is null")
                    .params(promptId, noteIds.toArray(Long[]::new)).update();
        }
    }

    int deleteForever(long id) {
        return jdbc.sql("delete from deleted_chat where id = ?").param(id).update();
    }

    int empty() {
        return jdbc.sql("delete from deleted_chat").update();
    }

    int deleteOlderThan(int days) {
        return jdbc.sql("delete from deleted_chat where deleted_at < now() - make_interval(days => ?)").param(days)
                .update();
    }

    long count(List<String> terms) {
        return bind(jdbc.sql("select count(*)" + FROM + where(terms)), terms).query(Long.class).single();
    }

    /** The ids of the first {@code limit} deleted chats that have every term, in the order of the bin's pages. */
    List<Long> ids(List<String> terms, int limit) {
        return bind(jdbc.sql("select d.id" + FROM + where(terms) + " order by d.deleted_at desc, d.id desc limit :limit"),
                terms).param("limit", limit).query(Long.class).list();
    }

    /** One page of the deleted chats that have every term in the question or the answer, last deleted first. */
    List<TrashPage.Item> page(List<String> terms, int limit, long offset, int keepDays) {
        String sql = """
                select d.id, d.workspace_id, coalesce(w.name, d.workspace) as workspace,
                       left(d.prompt, %d) as prompt_head, left(d.response, %d) as response_head,
                       d.chat->>'model' as model, d.chat->>'source' as source,
                       (d.chat->>'created_at')::timestamptz as created_at, d.chat->>'starred_at' is not null as starred,
                       jsonb_array_length(d.highlights) as highlight_count, d.deleted_at"""
                .formatted(PromptService.PROMPT_PREVIEW + 1, PromptService.PROMPT_PREVIEW + 1)
                + FROM + where(terms) + " order by d.deleted_at desc, d.id desc limit :limit offset :offset";
        return bind(jdbc.sql(sql), terms).param("limit", limit).param("offset", offset)
                .query((rs, row) -> item(rs, keepDays)).list();
    }

    /** Each term must be in the question or the answer, ignoring case; nothing in a term is special. */
    private static String where(List<String> terms) {
        StringBuilder sql = new StringBuilder();
        for (int i = 0; i < terms.size(); i++) {
            sql.append(" and (strpos(lower(d.prompt), lower(:t").append(i).append(")) > 0")
                    .append(" or strpos(lower(d.response), lower(:t").append(i).append(")) > 0)");
        }
        return sql.toString();
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, List<String> terms) {
        JdbcClient.StatementSpec bound = spec;
        for (int i = 0; i < terms.size(); i++) {
            bound = bound.param("t" + i, terms.get(i));
        }
        return bound;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static TrashPage.Item item(ResultSet rs, int keepDays) throws SQLException {
        Instant deleted = instant(rs, "deleted_at");
        return new TrashPage.Item(rs.getLong("id"), rs.getObject("workspace_id", Long.class), rs.getString("workspace"),
                Text.preview(rs.getString("prompt_head"), PromptService.PROMPT_PREVIEW),
                Text.preview(rs.getString("response_head"), PromptService.PROMPT_PREVIEW), rs.getString("model"),
                rs.getString("source"), instant(rs, "created_at"), rs.getBoolean("starred"),
                rs.getInt("highlight_count"), deleted, deleted.plus(Duration.ofDays(keepDays)));
    }

    private static Deleted deleted(ResultSet rs, int row) throws SQLException {
        Array notes = rs.getArray("note_ids");
        List<Long> noteIds = notes == null ? List.of() : Arrays.asList((Long[]) notes.getArray());
        return new Deleted(rs.getLong("id"), rs.getObject("workspace_id", Long.class), rs.getString("workspace"),
                rs.getString("prompt"), rs.getString("response"), rs.getString("chat"), rs.getString("content_hash"),
                instant(rs, "starred_at"), rs.getObject("star_rank", Long.class), rs.getString("highlights"), noteIds,
                rs.getBoolean("sync_made"));
    }
}
