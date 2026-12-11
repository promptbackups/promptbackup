package com.kvn.promptstore.conversation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.support.Text;

@Repository
class ConversationRepository {

    /** A conversation of the list, and how many the whole list has. */
    record Row(ConversationPage.Item item, long total) {
    }

    /** The most tags a conversation shows in the list. */
    static final int TAGS = 5;

    /**
     * Every chat in its conversation: chats with a conversation id by that id; the others in sessions, the way the
     * thread bar finds a session (the same AI tool in the same workspace, each chat less than an hour after the one
     * before), numbered in their workspace and tool. The scope ({@code %s}) narrows the chats before they are grouped.
     */
    private static final String GROUPED = """
            with scoped as (
                select p.id, p.workspace_id, p.conversation_id, p.conversation_title, p.source, p.created_at,
                       p.starred_at, p.pinned_at, p.pin_rank,
                       -- the bytes its question and answer take, read from their headers (the text isn't read)
                       octet_length(p.prompt)::bigint + octet_length(p.response) as text_bytes,
                       case when p.conversation_id is null
                             and p.created_at - lag(p.created_at) over chats > interval '60 minutes'
                            then 1 else 0 end as starts
                from prompt_entry p
                where true%s
                window chats as (partition by p.workspace_id, p.conversation_id is null, coalesce(p.source, '')
                                 order by p.created_at, p.id)
            ), keyed as (
                select s.*, sum(s.starts) over (partition by s.workspace_id, s.conversation_id is null,
                                                    coalesce(s.source, '')
                                                order by s.created_at, s.id) as session
                from scoped s
            ), grouped as (
                select k.workspace_id, k.conversation_id, count(*) as questions, count(k.starred_at) as starred,
                       min(k.created_at) as started_at, max(k.created_at) as last_at,
                       (array_agg(k.id order by k.created_at, k.id))[1] as first_id,
                       (array_agg(k.id order by k.created_at desc, k.id desc))[1] as last_id,
                       (array_agg(k.conversation_title order by k.created_at desc, k.id desc)
                            filter (where k.conversation_title is not null))[1] as title,
                       (array_agg(k.source order by k.created_at, k.id))[1] as source,
                       max(k.pinned_at) as pinned_at,
                       min(k.pin_rank) filter (where k.pinned_at is not null) as pin_rank,
                       array_agg(k.id) as ids, sum(k.text_bytes)::bigint as text_bytes
                from keyed k
                group by k.workspace_id, k.conversation_id,
                         case when k.conversation_id is null then coalesce(k.source, '') end,
                         case when k.conversation_id is null then k.session end
            )""";

    /**
     * The order of the pinned conversations: their places (the lowest of their chats'), then the ones without a
     * place (pinned before there were places, or after "newest pin first"), the newest pin first.
     */
    private static final String PINNED_ORDER = "g.pin_rank asc nulls last, g.pinned_at desc, g.first_id desc";

    /**
     * The chats that can be in a pinned conversation (the partial index finds the pinned ones): those of a pinned
     * conversation id, and the chats without one of the workspace and AI tool of a pinned chat without one, all of
     * them, so that a session reads as it does in the list.
     */
    private static final String PINNED_SCOPE = " and (p.conversation_id is not null and (p.workspace_id,"
            + " p.conversation_id) in (select h.workspace_id, h.conversation_id from prompt_entry h"
            + " where h.pinned_at is not null and h.conversation_id is not null)"
            + " or p.conversation_id is null and (p.workspace_id, coalesce(p.source, '')) in ("
            + "select h.workspace_id, coalesce(h.source, '') from prompt_entry h"
            + " where h.pinned_at is not null and h.conversation_id is null))";

    /**
     * For Largest first, after {@link #GROUPED}: the stored files each conversation's chats show (an address
     * {@code /api/attachments/<sha256>}, in any case, in the question or the answer), each file once per conversation,
     * with the bytes they take. Only the chats the trigram indexes find holding the address are read; each chat is
     * known by its conversation's first chat, the way {@code grouped} finds it. The scope ({@code %s}) is the list's.
     */
    private static final String FILES = """
            , member as (
                select k.id, first_value(k.id) over (partition by k.workspace_id, k.conversation_id,
                           case when k.conversation_id is null then coalesce(k.source, '') end,
                           case when k.conversation_id is null then k.session end
                           order by k.created_at, k.id) as first_id
                from keyed k
            ), shown as materialized (
                select distinct p.id, lower(m.found[1]) as sha256
                from prompt_entry p
                cross join lateral regexp_matches(p.prompt || ' ' || p.response,
                                                  '/api/attachments/([0-9a-f]{64})', 'gi') as m(found)
                where (p.prompt ilike '%%/api/attachments/%%' or p.response ilike '%%/api/attachments/%%')%s
            ), files as (
                select x.first_id, sum(a.size_bytes)::bigint as bytes, count(*)::integer as files
                from (select distinct mb.first_id, sh.sha256 from shown sh join member mb on mb.id = sh.id) x
                join attachment a on a.sha256 = x.sha256
                group by x.first_id
            )""";

    private final JdbcClient jdbc;

    ConversationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One page of the conversations that have every term in their name or their first question, ignoring case
     * (nothing in a term is special: "%" is a percent), in the order asked for, those pinned to the top first (in
     * the Pinned list's order).
     * {@code aiTools}: the page an AI tool reads, without the chats of the workspaces hidden from it, and in the
     * order asked for only: the pins are this app's own.
     */
    List<Row> page(Long workspaceId, List<String> terms, ConversationService.Order order, int limit, long offset,
            boolean aiTools) {
        return page(workspaceId, terms, order, limit, offset, null, aiTools);
    }

    /** As {@link #page}; {@code tidy}: only the conversations a tidy-up finds, each with its chats (null: all). */
    List<Row> page(Long workspaceId, List<String> terms, ConversationService.Order order, int limit, long offset,
            ConversationService.Tidy tidy, boolean aiTools) {
        Map<String, Object> params = new HashMap<>();
        params.put("limit", limit);
        params.put("offset", offset);
        String where = where(workspaceId, terms, tidy, params);
        String pinnedFirst = "g.pinned_at is null, g.pin_rank asc nulls last, g.pinned_at desc nulls last, ";
        String sql = select(scope(workspaceId, aiTools), where, (aiTools ? "" : pinnedFirst) + order.sql, order.sized);
        boolean withChats = tidy != null;
        return jdbc.sql(sql).params(params).query((rs, n) -> row(rs, withChats)).list();
    }

    /**
     * The chats of every conversation a tidy-up finds (each conversation's in the order they were kept), the last used
     * conversation first (as the list's first order).
     */
    List<List<Long>> tidyChats(Long workspaceId, List<String> terms, ConversationService.Tidy tidy) {
        Map<String, Object> params = new HashMap<>();
        String sql = GROUPED.formatted(scope(workspaceId, false)) + """

                select g.ids
                from grouped g
                join prompt_entry f on f.id = g.first_id
                where %s
                order by g.last_at desc, g.last_id desc""".formatted(where(workspaceId, terms, tidy, params));
        return jdbc.sql(sql).params(params).query((rs, n) -> chatIds(rs)).list();
    }

    /** Which chats are grouped: those of one workspace, those AI tools may read. */
    private static String scope(Long workspaceId, boolean aiTools) {
        return (workspaceId == null ? "" : " and p.workspace_id = :ws")
                + (aiTools ? " and " + com.kvn.promptstore.workspace.AiHidden.readableChat("p") : "");
    }

    /**
     * Which conversations are listed: each word in the name or the first question, in any case; in a tidy-up only the
     * short ones nothing was added to since the cut-off, none worth keeping (a starred answer, pinned to the top or
     * for AI tools, a reminder, a checklist item left to do, a note kept from it, a highlight). The cheap tests come
     * first: the lookups run only for the few conversations they leave.
     */
    private static String where(Long workspaceId, List<String> terms, ConversationService.Tidy tidy,
            Map<String, Object> params) {
        if (workspaceId != null) {
            params.put("ws", workspaceId);
        }
        StringBuilder where = new StringBuilder("true");
        for (int i = 0; i < terms.size(); i++) {
            params.put("t" + i, terms.get(i));
            where.append(" and (strpos(lower(coalesce(g.title, '')), lower(:t").append(i).append(")) > 0")
                    .append(" or strpos(lower(f.prompt), lower(:t").append(i).append(")) > 0)");
        }
        if (tidy != null) {
            params.put("atMost", tidy.atMost());
            params.put("cutoff", tidy.cutoff());
            where.append(' ').append("""
                     and g.questions <= :atMost and g.last_at < :cutoff and g.starred = 0 and g.pinned_at is null
                     and not exists (select 1 from prompt_entry x where x.id = any(g.ids)
                                     and (x.ai_pinned_at is not null or x.remind_on is not null
                                          or x.checklist_open > 0))
                     and not exists (select 1 from note n where n.source_prompt_id = any(g.ids))
                     and not exists (select 1 from highlight h where h.prompt_id = any(g.ids))""");
        }
        return where.toString();
    }

    /**
     * The conversations pinned to the top, in their order (their places, then the newest pin first), at most
     * {@code limit}. Only the chats that can be in one are grouped ({@link #PINNED_SCOPE}).
     */
    List<Row> pinned(int limit) {
        String sql = select(PINNED_SCOPE, "g.pinned_at is not null", PINNED_ORDER, false);
        return jdbc.sql(sql).params(Map.of("limit", limit, "offset", 0)).query(ConversationRepository::row).list();
    }

    /**
     * Every pinned conversation in its order, as the ids of its chats (those of a session as it reads, the ones
     * saved after it was pinned too), locking the pinned chats so that two orders made at once don't mix.
     */
    List<List<Long>> pinnedChats() {
        jdbc.sql("select id from prompt_entry where pinned_at is not null for update").query(Long.class).list();
        String sql = GROUPED.formatted(PINNED_SCOPE) + """

                select g.ids from grouped g where g.pinned_at is not null order by %s""".formatted(PINNED_ORDER);
        return jdbc.sql(sql).query((rs, n) -> Arrays.asList((Long[]) rs.getArray("ids").getArray())).list();
    }

    /**
     * Gives the pinned ones of these chats these places (one for each chat, lowest first), writing only the places
     * that change.
     */
    void placePinned(List<Long> ids, List<Long> places) {
        jdbc.sql("""
                update prompt_entry p set pin_rank = v.place
                from unnest(cast(:ids as bigint[]), cast(:places as bigint[])) as v(id, place)
                where p.id = v.id and p.pinned_at is not null and p.pin_rank is distinct from v.place""")
                .param("ids", ids.toArray(Long[]::new)).param("places", places.toArray(Long[]::new)).update();
    }

    /** Takes every pinned conversation's place away: the Pinned list goes back to the newest pin first. */
    void clearPinPlaces() {
        jdbc.sql("update prompt_entry set pin_rank = null where pin_rank is not null").update();
    }

    /** Whether a chat with this id is here (not deleted). */
    boolean chatExists(long id) {
        return jdbc.sql("select exists (select 1 from prompt_entry where id = ?)").param(id).query(Boolean.class)
                .single();
    }

    /**
     * The conversations of the chats in {@code scope}, those {@code where} holds, in {@code order}, one page;
     * {@code sized}: with the space each takes ({@code bytes}, {@code files}), which only Largest first works out.
     */
    private static String select(String scope, String where, String order, boolean sized) {
        return GROUPED.formatted(scope) + (sized ? FILES.formatted(scope) : "") + """

                select g.*, w.name as workspace, left(f.prompt, %d) as question, count(*) over () as total,
                       %s,
                       -- its chats' tags, counted for the page shown only
                       (select coalesce(array_agg(x.tag order by x.n desc, x.tag), '{}')
                        from (select t.tag, count(*) as n from prompt_entry pe, unnest(pe.tags) as t(tag)
                              where pe.id = any(g.ids) group by t.tag order by n desc, t.tag limit %d) x) as tags
                from grouped g
                join prompt_entry f on f.id = g.first_id
                join workspace w on w.id = g.workspace_id%s
                where %s
                order by %s
                limit :limit offset :offset""".formatted(ConversationService.QUESTION_PREVIEW + 1,
                sized ? "g.text_bytes + coalesce(fl.bytes, 0) as bytes, coalesce(fl.files, 0) as files"
                        : "null::bigint as bytes, null::integer as files",
                TAGS, sized ? "\n                left join files fl on fl.first_id = g.first_id" : "", where, order);
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return row(rs, false);
    }

    /** {@code withChats}: the conversation's chats too (a tidy-up), else null. */
    private static Row row(ResultSet rs, boolean withChats) throws SQLException {
        String conversationId = rs.getString("conversation_id");
        int questions = rs.getInt("questions");
        String kind = conversationId != null ? "conversation" : questions == 1 ? "single" : "session";
        return new Row(new ConversationPage.Item(kind, rs.getLong("workspace_id"), rs.getString("workspace"),
                conversationId, rs.getString("title"),
                Text.preview(rs.getString("question"), ConversationService.QUESTION_PREVIEW), rs.getLong("first_id"),
                rs.getLong("last_id"), questions, rs.getInt("starred"), rs.getString("source"),
                instant(rs, "started_at"), instant(rs, "last_at"), tags(rs), optionalInstant(rs, "pinned_at"),
                rs.getObject("bytes", Long.class), rs.getObject("files", Integer.class),
                withChats ? chatIds(rs) : null), rs.getLong("total"));
    }

    /** A conversation's chats (its {@code ids}), in the order they were kept. */
    private static List<Long> chatIds(ResultSet rs) throws SQLException {
        Long[] ids = (Long[]) rs.getArray("ids").getArray();
        Arrays.sort(ids);
        return List.of(ids);
    }

    private static List<String> tags(ResultSet rs) throws SQLException {
        java.sql.Array tags = rs.getArray("tags");
        return tags == null ? List.of() : List.of((String[]) tags.getArray());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant optionalInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }
}
