package com.kvn.promptstore.highlight;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.Text;

@Repository
class HighlightRepository {

    private static final String COLUMNS = "id, prompt_id, field, quote, prefix, suffix, position, note, kind, "
            + "outdated_at, created_at, updated_at";

    /** Every highlight with its chat; the search adds its conditions after {@code where true}. */
    private static final String FROM = """
             from highlight h
             join prompt_entry p on p.id = h.prompt_id
             join workspace w on w.id = p.workspace_id
            where true""";

    /** A highlight and its chat, for the list and for a note of them. */
    private static final String ITEM_COLUMNS = """
            select h.id, h.prompt_id, h.field, h.quote, h.note, h.kind, h.outdated_at, h.created_at, h.updated_at,
                   p.workspace_id, w.name as workspace, left(p.prompt, %d) as prompt_head,
                   p.created_at as prompt_created_at,
                   p.model, p.source, p.conversation_title""".formatted(PromptService.PROMPT_PREVIEW + 1);

    private final JdbcClient jdbc;

    HighlightRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean chatExists(long promptId) {
        return jdbc.sql("select exists(select 1 from prompt_entry where id = ?)").param(promptId).query(Boolean.class)
                .single();
    }

    long countOfChat(long promptId) {
        return jdbc.sql("select count(*) from highlight where prompt_id = ?").param(promptId).query(Long.class).single();
    }

    /** A chat's highlights in the order of its text: the question's first. */
    List<Highlight> ofChat(long promptId) {
        return jdbc.sql("select " + COLUMNS + " from highlight where prompt_id = ? "
                + "order by field = 'response', position, id").param(promptId).query(HighlightRepository::map).list();
    }

    /**
     * The marks of these chats, by chat, each chat's in the order of its text (the question's first): at most
     * {@code most} of one chat, its decisions, open questions and dead ends that hold, then those that no longer hold,
     * before its plain highlights, each passage cut to {@code cut} characters (whole ones: never half of one).
     */
    Map<Long, List<ChatMark>> marksOf(Collection<Long> promptIds, int most, int cut) {
        Map<Long, List<ChatMark>> byChat = new LinkedHashMap<>();
        jdbc.sql("""
                select id, prompt_id, kind, field, left(quote, :cut) as quote,
                       greatest(char_length(quote) - :cut, 0) as cut, note, created_at, outdated_at, of_chat
                from (select h.id, h.prompt_id, h.kind, h.field, h.quote, h.position, h.note, h.created_at,
                             h.outdated_at,
                             row_number() over (partition by h.prompt_id order by h.kind is null,
                                 h.outdated_at is not null, h.field = 'response', h.position, h.id) as pick,
                             count(*) over (partition by h.prompt_id) as of_chat
                      from highlight h
                      where h.prompt_id = any(:ids::bigint[])) m
                where pick <= :most
                order by prompt_id, field = 'response', position, id""")
                .param("cut", cut).param("most", most).param("ids", promptIds.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    ChatMark mark = new ChatMark(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("kind"),
                            rs.getString("field"), rs.getString("quote"), rs.getInt("cut"), rs.getString("note"),
                            instant(rs, "created_at"), instantOrNull(rs, "outdated_at"), rs.getInt("of_chat"));
                    byChat.computeIfAbsent(mark.promptId(), id -> new ArrayList<>()).add(mark);
                });
        return byChat;
    }

    Optional<Highlight> find(long id) {
        return jdbc.sql("select " + COLUMNS + " from highlight where id = ?").param(id).query(HighlightRepository::map)
                .optional();
    }

    Highlight insert(long promptId, String field, String quote, String prefix, String suffix, int position,
            String note, String kind) {
        return jdbc.sql("insert into highlight(prompt_id, field, quote, prefix, suffix, position, note, kind) "
                + "values (?, ?, ?, ?, ?, ?, ?, ?) returning " + COLUMNS)
                .params(promptId, field, quote, prefix, suffix, position, note, kind).query(HighlightRepository::map)
                .single();
    }

    /** A highlight from a backup, with its own times (when it stopped holding: null while it holds). */
    void insert(long promptId, String field, String quote, String prefix, String suffix, int position, String note,
            String kind, Instant outdatedAt, Instant createdAt, Instant updatedAt) {
        jdbc.sql("insert into highlight(prompt_id, field, quote, prefix, suffix, position, note, kind, outdated_at, "
                + "created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(promptId, field, quote, prefix, suffix, position, note, kind,
                        outdatedAt == null ? null : outdatedAt.atOffset(ZoneOffset.UTC),
                        createdAt.atOffset(ZoneOffset.UTC), updatedAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    /** Whether the chat already has this passage highlighted at this place. */
    boolean exists(long promptId, String field, int position, String quote) {
        return jdbc.sql("select exists(select 1 from highlight where prompt_id = ? and field = ? and position = ? "
                + "and quote = ?)").params(promptId, field, position, quote).query(Boolean.class).single();
    }

    int updateNote(long id, String note) {
        return jdbc.sql("update highlight set note = ?, updated_at = now() where id = ?").params(note, id).update();
    }

    /** Another kind starts the mark afresh: it holds again. */
    int updateKind(long id, String kind) {
        return jdbc.sql("""
                update highlight
                set kind = ?, outdated_at = case when kind is distinct from cast(? as varchar) then null
                                                 else outdated_at end,
                    updated_at = now()
                where id = ?""").params(kind, kind, id).update();
    }

    /**
     * Says the mark no longer holds (keeping when it first stopped holding), or holds again; only a decision, an open
     * question or a dead end can stop holding: 0 for a plain one, as for one that isn't there.
     */
    int updateOutdated(long id, boolean outdated) {
        return jdbc.sql("""
                update highlight
                set outdated_at = case when ? then coalesce(outdated_at, now()) end, updated_at = now()
                where id = ? and (not ? or kind is not null)""").params(outdated, id, outdated).update();
    }

    /**
     * Says these marks no longer hold, of those that still did (a plain one, one that no longer held and one that isn't
     * there are passed over); the ids it changed, the smallest first.
     */
    List<Long> outdate(Collection<Long> ids) {
        return jdbc.sql("""
                update highlight set outdated_at = now(), updated_at = now()
                where id = any(?::bigint[]) and kind is not null and outdated_at is null
                returning id""").param(ids.toArray(Long[]::new)).query(Long.class).list().stream().sorted().toList();
    }

    /** New text for a highlight whose passage changed in its chat; its note and times stay. */
    void updateText(long id, String quote, String prefix, String suffix, String note) {
        jdbc.sql("update highlight set quote = ?, prefix = ?, suffix = ?, note = ? where id = ?")
                .params(quote, prefix, suffix, note, id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from highlight where id = ?").param(id).update();
    }

    /**
     * How many there are; {@code aiTools}: as an AI tool counts them, the workspaces hidden from it left out;
     * {@code outdated}: also those that no longer hold.
     */
    long count(Long workspaceId, List<String> kinds, List<String> terms, boolean aiTools, boolean outdated) {
        return bind(jdbc.sql("select count(*)" + FROM + where(workspaceId, kinds, terms, aiTools, outdated)),
                workspaceId, kinds, terms).query(Long.class).single();
    }

    /**
     * One page of every highlight of these kinds that has all the terms in its passage or its note: what still holds
     * first (ix_highlight_holding), newest first; with only what holds, simply newest first (ix_highlight_created and
     * ix_highlight_kind: a key that is the same for every row would only cost a sort).
     */
    List<HighlightPage.Item> page(Long workspaceId, List<String> kinds, List<String> terms, int limit, long offset,
            boolean aiTools, boolean outdated) {
        String order = outdated ? "h.outdated_at is not null, h.created_at desc, h.id desc"
                : "h.created_at desc, h.id desc";
        String sql = ITEM_COLUMNS + FROM + where(workspaceId, kinds, terms, aiTools, outdated)
                + " order by " + order + " limit :limit offset :offset";
        return bind(jdbc.sql(sql), workspaceId, kinds, terms).param("limit", limit).param("offset", offset)
                .query(HighlightRepository::item).list();
    }

    /**
     * Every highlight that has all the terms, the way a note reads them: the chat asked first first, then in a chat the
     * question's before the answer's, each by where it starts.
     */
    List<HighlightPage.Item> inReadingOrder(Long workspaceId, List<String> kinds, List<String> terms, boolean outdated,
            int limit) {
        String sql = ITEM_COLUMNS + FROM + where(workspaceId, kinds, terms, false, outdated)
                + " order by p.created_at, p.id, h.field = 'response', h.position, h.id limit :limit";
        return bind(jdbc.sql(sql), workspaceId, kinds, terms).param("limit", limit).query(HighlightRepository::item)
                .list();
    }

    /**
     * The highlights of these chats, of the kinds given (none: every kind), in the order of the chats (the one asked
     * first first) and of their text (the question's before the answer's), each saying whether it still holds.
     */
    List<HighlightPage.Item> inChats(List<Long> promptIds, List<String> kinds, int limit) {
        String sql = ITEM_COLUMNS + FROM + " and h.prompt_id in (:chats)" + where(null, kinds, List.of(), false, true)
                + " order by p.created_at, p.id, h.field = 'response', h.position, h.id limit :limit";
        return bind(jdbc.sql(sql), null, kinds, List.of()).param("chats", promptIds).param("limit", limit)
                .query(HighlightRepository::item).list();
    }

    /**
     * Only highlights of the kinds given (none: every one), and only those that still hold unless {@code outdated};
     * each term must be in the passage or the note, ignoring case; nothing in a term is special ("%" is a percent).
     */
    private static String where(Long workspaceId, List<String> kinds, List<String> terms, boolean aiTools,
            boolean outdated) {
        StringBuilder sql = new StringBuilder();
        if (workspaceId != null) {
            sql.append(" and p.workspace_id = :ws");
        }
        if (aiTools) {
            sql.append(" and ").append(com.kvn.promptstore.workspace.AiHidden.readableChat("p"));
        }
        if (!kinds.isEmpty()) {
            sql.append(" and h.kind in (:kinds)");
        }
        if (!outdated) {
            sql.append(" and h.outdated_at is null");
        }
        for (int i = 0; i < terms.size(); i++) {
            sql.append(" and (strpos(lower(h.quote), lower(:t").append(i).append(")) > 0")
                    .append(" or strpos(lower(coalesce(h.note, '')), lower(:t").append(i).append(")) > 0)");
        }
        return sql.toString();
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, Long workspaceId, List<String> kinds,
            List<String> terms) {
        JdbcClient.StatementSpec bound = workspaceId == null ? spec : spec.param("ws", workspaceId);
        if (!kinds.isEmpty()) {
            bound = bound.param("kinds", kinds);
        }
        for (int i = 0; i < terms.size(); i++) {
            bound = bound.param("t" + i, terms.get(i));
        }
        return bound;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }

    private static Highlight map(ResultSet rs, int row) throws SQLException {
        return new Highlight(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("field"), rs.getString("quote"),
                rs.getString("prefix"), rs.getString("suffix"), rs.getInt("position"), rs.getString("note"),
                rs.getString("kind"), instantOrNull(rs, "outdated_at"), instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static HighlightPage.Item item(ResultSet rs, int row) throws SQLException {
        return new HighlightPage.Item(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("field"),
                rs.getString("quote"), rs.getString("note"), rs.getString("kind"), instantOrNull(rs, "outdated_at"),
                instant(rs, "created_at"), instant(rs, "updated_at"),
                rs.getLong("workspace_id"), rs.getString("workspace"),
                Text.preview(rs.getString("prompt_head"), PromptService.PROMPT_PREVIEW),
                instant(rs, "prompt_created_at"), rs.getString("model"), rs.getString("source"),
                rs.getString("conversation_title"));
    }
}
