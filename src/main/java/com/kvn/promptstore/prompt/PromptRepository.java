package com.kvn.promptstore.prompt;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.search.ChatContents;
import com.kvn.promptstore.search.ContentKind;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.Snippets;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.search.TextSearchSql;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.tagging.TagExtractor;
import com.kvn.promptstore.tagging.Tagging;

@Repository
class PromptRepository {

    static final String SELECT_FULL = """
            select p.id, p.workspace_id, w.name as workspace, p.prompt, p.response, p.model, p.source,
                   p.conversation_id, p.tags, p.created_at, p.updated_at, p.starred_at, p.conversation_title,
                   p.chapter, p.remind_on, p.set_aside_at, p.ai_hidden_at, p.ai_pinned_at, p.question_name,
                   p.pinned_at
            from prompt_entry p join workspace w on w.id = p.workspace_id
            """;

    private final JdbcClient jdbc;

    PromptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts the exchange unless the same content already exists in the workspace; returns the new id if inserted. */
    Optional<Long> insertIfAbsent(long workspaceId, String prompt, String response, String model, String source,
            String conversationId, String conversationTitle, Tagging.Tags tags, String hash,
            java.time.Instant capturedAt) {
        java.time.OffsetDateTime created = capturedAt == null ? null : capturedAt.atOffset(java.time.ZoneOffset.UTC);
        return jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, conversation_id,
                                         conversation_title, tags, auto_tags, tagged_version, content_hash, created_at,
                                         updated_at, ai_hidden_at, ai_pinned_at, pinned_at, pin_rank)
                values (?, ?, ?, ?, ?, ?, ?, ?::text[], ?::text[], ?, ?, coalesce(cast(? as timestamptz), now()),
                        coalesce(cast(? as timestamptz), now()),
                        (select min(h.ai_hidden_at) from prompt_entry h where h.workspace_id = ?
                                and h.conversation_id = ? and h.ai_hidden_at is not null),
                        (select min(h.ai_pinned_at) from prompt_entry h where h.workspace_id = ?
                                and h.conversation_id = ? and h.ai_pinned_at is not null),
                        (select min(h.pinned_at) from prompt_entry h where h.workspace_id = ?
                                and h.conversation_id = ? and h.pinned_at is not null),
                        (select min(h.pin_rank) from prompt_entry h where h.workspace_id = ?
                                and h.conversation_id = ? and h.pinned_at is not null))
                on conflict (workspace_id, content_hash) do nothing
                returning id""")
                .params(workspaceId, prompt, response, model, source, conversationId, conversationTitle,
                        array(tags.all()), array(tags.auto()), tags.version(), hash, created, created, workspaceId,
                        conversationId, workspaceId, conversationId, workspaceId, conversationId, workspaceId,
                        conversationId)
                .query(Long.class).optional();
    }

    Optional<Long> findIdByHash(long workspaceId, String hash) {
        return jdbc.sql("select id from prompt_entry where workspace_id = ? and content_hash = ?")
                .params(workspaceId, hash).query(Long.class).optional();
    }

    Optional<PromptEntry> findById(long id) {
        return jdbc.sql(SELECT_FULL + " where p.id = ?").param(id).query(PromptRepository::mapEntry).optional();
    }

    int update(long id, long workspaceId, String prompt, String response, String model, String source,
            String conversationId, Tagging.Tags tags, String hash) {
        return jdbc.sql("""
                update prompt_entry
                set workspace_id = ?, prompt = ?, response = ?, model = ?, source = ?, conversation_id = ?,
                    tags = ?::text[], auto_tags = ?::text[], tagged_version = ?, content_hash = ?, updated_at = now()
                where id = ?""")
                .params(workspaceId, prompt, response, model, source, conversationId, array(tags.all()),
                        array(tags.auto()), tags.version(), hash, id)
                .update();
    }

    /** The chat {@code source} saved for this conversation with this text, in this workspace. */
    Optional<Long> findImported(long workspaceId, String hash, String source, String conversationId) {
        return jdbc.sql("""
                select id from prompt_entry
                where workspace_id = ? and content_hash = ? and source = ? and conversation_id = ?""")
                .params(workspaceId, hash, source, conversationId).query(Long.class).optional();
    }

    List<PromptService.StoredChat> importedOf(long workspaceId, String source, String conversationId) {
        return jdbc.sql("""
                select id, prompt, response, created_at, updated_at <> created_at as edited, import_parts::text as parts
                from prompt_entry
                where workspace_id = ? and source = ? and conversation_id = ? order by created_at, id""")
                .params(workspaceId, source, conversationId)
                .query((rs, n) -> new PromptService.StoredChat(rs.getLong("id"), rs.getString("prompt"),
                        rs.getString("response"), instant(rs, "created_at"), rs.getBoolean("edited"),
                        rs.getString("parts")))
                .list();
    }

    Optional<Long> workspaceOf(long id) {
        return jdbc.sql("select workspace_id from prompt_entry where id = ?").param(id).query(Long.class).optional();
    }

    /**
     * Only the question and answer (an import putting pictures in), and only while the chat still is what that
     * import's source saved for that conversation with that text: tags, dates and the rest stay. 0 when it isn't.
     */
    /** What the importer keeps with a chat it saved from parts of a download; not an edit of the chat. */
    void setImportParts(long id, String json) {
        jdbc.sql("update prompt_entry set import_parts = cast(? as jsonb) where id = ?").params(json, id).update();
    }

    int replaceImportedText(long id, String oldHash, String source, String conversationId, String prompt,
            String response, String hash) {
        return jdbc.sql("""
                update prompt_entry set prompt = ?, response = ?, content_hash = ?
                where id = ? and content_hash = ? and source = ? and conversation_id = ?
                  and updated_at = created_at""") // never one the user edited
                .params(prompt, response, hash, id, oldHash, source, conversationId).update();
    }

    /** What the row says about its tags: all of them, the automatic part, and who set them. */
    Tagging.State tagState(long id) {
        return jdbc.sql("select tags, auto_tags, tagged_version from prompt_entry where id = ?").param(id)
                .query((rs, n) -> new Tagging.State(array(rs, "tags"), array(rs, "auto_tags"),
                        rs.getShort("tagged_version")))
                .single();
    }

    /** A prompt still to be tagged by the current extractor (the backfill). */
    record Untagged(long id, String prompt, String response, List<String> tags, List<String> autoTags) {
    }

    List<Untagged> untagged(short version, int limit) {
        return jdbc.sql("""
                select id, left(prompt, ?) as prompt, left(response, ?) as response, tags, auto_tags from prompt_entry
                where tagged_version < ? order by id limit ?""")
                // only what the extractor reads: rows can hold megabytes
                .params(TagExtractor.MAX_CHARS, TagExtractor.MAX_CHARS, version, limit)
                .query((rs, n) -> new Untagged(rs.getLong("id"), rs.getString("prompt"), rs.getString("response"),
                        array(rs, "tags"), array(rs, "auto_tags")))
                .list();
    }

    /** Stores backfilled tags unless the row was tagged meanwhile (for example by a person editing it). */
    int retag(long id, Tagging.Tags tags, short version) {
        return jdbc.sql("""
                update prompt_entry set tags = ?::text[], auto_tags = ?::text[], tagged_version = ?
                where id = ? and tagged_version < ?""")
                .params(array(tags.all()), array(tags.auto()), version, id, version).update();
    }

    private static String[] array(List<String> values) {
        return values.toArray(String[]::new);
    }

    private static List<String> array(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    boolean exists(long id) {
        return jdbc.sql("select exists(select 1 from prompt_entry where id = ?)").param(id).query(Boolean.class).single();
    }

    /** A chat and its tags. */
    record TagRow(long id, List<String> tags) {
    }

    /** The tags of these chats, locked until the transaction ends (in id order, so two callers never deadlock). */
    List<TagRow> tagsForUpdate(List<Long> ids) {
        return jdbc.sql("""
                select id, tags from prompt_entry where id = any(cast(:ids as bigint[])) order by id for update""")
                .param("ids", ids.toArray(Long[]::new))
                .query((rs, n) -> new TagRow(rs.getLong("id"), array(rs, "tags"))).list();
    }

    /** The tags of these chats with how many have each, the most used first, then A to Z. */
    List<PromptTagger.TagCount> tagCounts(List<Long> ids) {
        return jdbc.sql("""
                select t.tag, count(*) as n from prompt_entry p, unnest(p.tags) as t(tag)
                where p.id = any(cast(:ids as bigint[])) group by t.tag order by n desc, t.tag""")
                .param("ids", ids.toArray(Long[]::new))
                .query((rs, row) -> new PromptTagger.TagCount(rs.getString("tag"), rs.getLong("n"))).list();
    }

    /** Tags a person chose for a chat (Tag selected): kept as they are, never worked out again. */
    void setChosenTags(long id, List<String> tags) {
        jdbc.sql("update prompt_entry set tags = ?::text[], auto_tags = '{}', tagged_version = ? where id = ?")
                .params(array(tags), Tagging.CHOSEN, id).update();
    }

    /**
     * Earlier answers to similar questions. Up to 12 distinctive words of the question (its longest stems, plain
     * letters and digits only, so they can be quoted safely; from the start of the answer as well when the question
     * has fewer than 3), then other prompts containing at least two of them (or the only one), most shared words
     * first. The search index finds the candidates; only the best 100 by rank are counted word by word. The rest of
     * the same conversation is left out: the thread shows it.
     */
    List<PromptSummary> related(long id, int limit) {
        String sql = """
                with src as (
                    select prompt, response, workspace_id, conversation_id from prompt_entry where id = :id
                ), prompt_words as (
                    select distinct w.lexeme from src, unnest(to_tsvector('english', left(src.prompt, 4000))) w
                    where w.lexeme ~ '^[[:alnum:]]{3,60}$' and w.lexeme !~ '^[0-9]+$'
                ), answer_words as (
                    select distinct w.lexeme from src, unnest(to_tsvector('english', left(src.response, 2000))) w
                    where w.lexeme ~ '^[[:alnum:]]{3,60}$' and w.lexeme !~ '^[0-9]+$'
                      and (select count(*) from prompt_words) < 3
                ), terms as (
                    select lexeme from (select lexeme from prompt_words union select lexeme from answer_words) t
                    order by length(lexeme) desc, lexeme
                    limit 12
                ), q as (
                    select string_agg(quote_literal(lexeme), ' | ')::tsquery as query, count(*) as n from terms
                ), candidates as (
                    select p.id, ts_rank(p.prompt_tsv, q.query) as rank
                    from prompt_entry p cross join q
                    where q.n > 0 and p.id <> :id and p.prompt_tsv @@ q.query
                      and not exists (select 1 from src where src.conversation_id = p.conversation_id
                                                          and src.workspace_id = p.workspace_id)
                    order by rank desc, p.id desc
                    limit 100
                ), scored as (
                    select c.id, c.rank,
                           (select count(*) from terms t where p.prompt_tsv @@ quote_literal(t.lexeme)::tsquery) as shared
                    from candidates c join prompt_entry p on p.id = c.id
                )
                select p.id, p.workspace_id, w.name as workspace,
                       left(p.prompt, %d) as prompt_head, length(p.prompt) as prompt_len,
                       left(p.response, %d) as response_head, length(p.response) as response_len,
                       p.model, p.source, p.tags, p.created_at, p.updated_at, p.starred_at, p.conversation_title,
                       p.remind_on, p.ai_hidden_at, p.ai_pinned_at, s.shared::float8 / q.n as score,
                       null as prompt_snippet, null as response_snippet
                from scored s join prompt_entry p on p.id = s.id join workspace w on w.id = p.workspace_id cross join q
                where s.shared >= least(2, q.n)
                order by s.shared desc, s.rank desc, p.created_at desc
                limit :limit""".formatted(PromptService.PROMPT_PREVIEW + 1, PromptService.RESPONSE_PREVIEW + 1);
        return jdbc.sql(sql).param("id", id).param("limit", limit).query((rs, row) -> mapSummary(rs)).list();
    }

    /** The fewest characters besides white space a question needs to have other answers: "continue" has 8. */
    static final int SAME_QUESTION_MIN = PromptService.SAME_QUESTION_MIN;
    /** Answers to one question listed at most (the newest, and the chat asked about). */
    static final int SAME_QUESTION_LIMIT = 50;

    /**
     * The answers to the same question as chat {@code :id}: the same characters besides white space, whatever their
     * case, found through idx_prompt_entry_question (V15), whose expression the where clause repeats word for word.
     * Nothing when the question is shorter than {@code :min}. The chat itself first, then the newest; {@code total}
     * counts them all.
     */
    static final String SAME_QUESTION = """
            with src as (
                select regexp_replace(prompt, '\\s+', '', 'g') as question from prompt_entry where id = :id
            )
            select p.id, p.workspace_id, w.name as workspace, p.model, p.source, p.created_at, p.starred_at,
                   count(*) over () as total
            from src cross join prompt_entry p join workspace w on w.id = p.workspace_id
            where char_length(src.question) >= :min
              and md5(lower(regexp_replace(p.prompt, '\\s+', '', 'g'))) = md5(lower(src.question))
            order by p.id = :id desc, p.created_at desc, p.id desc
            limit :limit""";

    private record AnswerRow(SameQuestion.Answer answer, int total) {
    }

    /**
     * The chats of the workspace (its name, any case) asking this question saved from {@code from} up to, not
     * including, {@code until}, that may be the exchange an import is saving: one the importing AI tool saved itself
     * (its source, in lower case, starts with {@code tools} or is {@code unnamed}, null: none; never one of the
     * {@code imports}) that no other request of an import stands for (import_match, V44), whatever the question's
     * length; or one this import ({@code source}) saved before for the same {@code conversation}, or took for it (one
     * taken by its exact text stays taken when the answer reads otherwise later). Another tool's or import's chat never
     * is. Best first: this conversation's own (saved by it, or an AI tool's it took before), then the one with the same
     * {@code response}, then the one saved nearest the exchange's {@code end}. The same question: the same characters
     * besides white space, whatever their case, found through idx_prompt_entry_question (V15), whose expression the
     * where clause repeats word for word.
     */
    List<PromptService.SavedChat> savedDuring(String workspace, String prompt, String response, Instant from,
            Instant until, Instant end, Collection<String> imports, String source, String conversation, String tools,
            String unnamed) {
        return jdbc.sql("""
                select p.id, coalesce(p.source = cast(:source as text)
                                      and p.conversation_id = cast(:conversation as text), false)
                             or exists (select 1 from import_match m where m.prompt_id = p.id
                                 and m.source = cast(:source as text)
                                 and m.conversation_id = cast(:conversation as text)) as ours,
                       coalesce(p.response = cast(:response as text), false) as same
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where lower(w.name) = lower(:workspace)
                  and md5(lower(regexp_replace(p.prompt, '\\s+', '', 'g')))
                      = md5(lower(regexp_replace(cast(:prompt as text), '\\s+', '', 'g')))
                  and p.created_at >= :from and p.created_at < :until
                  and (((starts_with(lower(p.source), cast(:tools as text)) or lower(p.source) = cast(:unnamed as text))
                        and lower(p.source) not in (:imports)
                        and not exists (select 1 from import_match m where m.prompt_id = p.id
                            and (m.source, m.conversation_id)
                                is distinct from (cast(:source as text), cast(:conversation as text))))
                       or (p.source = cast(:source as text) and p.conversation_id = cast(:conversation as text))
                       or exists (select 1 from import_match m where m.prompt_id = p.id
                           and m.source = cast(:source as text) and m.conversation_id = cast(:conversation as text)))
                order by ours desc, same desc, abs(extract(epoch from p.created_at - cast(:end as timestamptz))), p.id
                limit 50""")
                .param("workspace", workspace).param("prompt", prompt).param("response", response)
                .param("from", from.atOffset(ZoneOffset.UTC)).param("until", until.atOffset(ZoneOffset.UTC))
                .param("end", end.atOffset(ZoneOffset.UTC))
                .param("imports", imports).param("source", source).param("conversation", conversation)
                .param("tools", tools).param("unnamed", unnamed)
                .query((rs, n) -> new PromptService.SavedChat(rs.getLong("id"), rs.getBoolean("ours"),
                        rs.getBoolean("same"))).list();
    }

    /**
     * Records that a chat (its source in lower case none of the {@code imports} and not matching {@code others})
     * stands for a request of this import's {@code conversation}; whether it does now (false: another request's
     * already, an import's chat or another AI tool's).
     */
    boolean claim(long id, Collection<String> imports, String others, String source, String conversation) {
        return jdbc.sql("""
                insert into import_match (prompt_id, source, conversation_id)
                select p.id, :source, :conversation from prompt_entry p
                where p.id = :id and (p.source is null or (lower(p.source) not in (:imports)
                      and not coalesce(lower(p.source) ~ cast(:others as text), false)))
                on conflict (prompt_id) do update set matched_at = import_match.matched_at
                    where import_match.source = excluded.source
                      and import_match.conversation_id = excluded.conversation_id
                returning prompt_id""")
                .param("id", id).param("imports", imports).param("others", others).param("source", source)
                .param("conversation", conversation).query(Long.class).optional().isPresent();
    }

    /**
     * The workspace holding the most chats an import ({@code source}) saved of this conversation, if any: one look
     * per workspace, so the conversation index serves it.
     */
    Optional<String> conversationWorkspace(String source, String conversation) {
        return jdbc.sql("""
                select w.name from workspace w
                cross join lateral (select count(*) as chats, min(p.created_at) as first from prompt_entry p
                    where p.workspace_id = w.id and p.conversation_id = :conversation and p.source = :source) c
                where c.chats > 0
                order by c.chats desc, c.first, w.id
                limit 1""")
                .param("conversation", conversation).param("source", source)
                .query(String.class).optional();
    }

    /** Every answer to the same question as chat id, oldest first (see {@link SameQuestion}). */
    SameQuestion sameQuestion(long id) {
        List<AnswerRow> rows = jdbc.sql(SAME_QUESTION).param("id", id).param("min", SAME_QUESTION_MIN)
                .param("limit", SAME_QUESTION_LIMIT)
                .query((rs, n) -> new AnswerRow(answer(rs), rs.getInt("total"))).list();
        if (rows.isEmpty()) { // a question too short to tell: the chat alone
            rows = jdbc.sql("""
                    select p.id, p.workspace_id, w.name as workspace, p.model, p.source, p.created_at, p.starred_at
                    from prompt_entry p join workspace w on w.id = p.workspace_id
                    where p.id = :id""").param("id", id).query((rs, n) -> new AnswerRow(answer(rs), 1)).list();
        }
        List<SameQuestion.Answer> answers = rows.stream().map(AnswerRow::answer)
                .sorted(java.util.Comparator.comparing(SameQuestion.Answer::createdAt)
                        .thenComparingLong(SameQuestion.Answer::id))
                .toList();
        return new SameQuestion(rows.isEmpty() ? 0 : rows.getFirst().total(), answers);
    }

    private static SameQuestion.Answer answer(ResultSet rs) throws SQLException {
        return new SameQuestion.Answer(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"),
                rs.getString("model"), rs.getString("source"), instant(rs, "created_at"),
                optionalInstant(rs, "starred_at"));
    }

    /** Exchanges returned on each side of the open one in a thread. */
    static final int THREAD_REACH = 250;
    static final int THREAD_PREVIEW = 160;

    /** What an exchange's thread is worked out from: its workspace, conversation id, AI tool and time. */
    record ThreadSeed(long workspaceId, String conversationId, String source, OffsetDateTime createdAt) {
    }

    /** One exchange of a thread with its 1-based position and the thread's size. */
    record ThreadRow(ThreadView.Item item, int position, int total) {
    }

    Optional<ThreadSeed> threadSeed(long id) {
        return jdbc.sql("select workspace_id, conversation_id, source, created_at from prompt_entry where id = ?")
                .param(id)
                .query((rs, n) -> new ThreadSeed(rs.getLong("workspace_id"), rs.getString("conversation_id"),
                        rs.getString("source"), rs.getObject("created_at", OffsetDateTime.class)))
                .optional();
    }

    /** The exchanges with the same conversation id in the workspace. */
    private static final String CONVERSATION_ROWS = """
            select p.id, p.created_at, left(p.prompt, 400) as head, p.model, p.starred_at, p.chapter, p.set_aside_at,
                   p.question_name
            from prompt_entry p
            where p.workspace_id = :ws and p.conversation_id = :conversation""";

    /**
     * The session of an exchange without a conversation id: the same AI tool in the same workspace, each exchange
     * less than an hour after the one before, looked for within a day on either side.
     */
    private static final String SESSION_ROWS = """
            with nearby as (
                select p.id, p.created_at, left(p.prompt, 400) as head, p.model, p.starred_at, p.chapter,
                       p.set_aside_at, p.question_name
                from prompt_entry p
                where p.workspace_id = :ws and p.conversation_id is null
                  and coalesce(p.source, '') = coalesce(cast(:source as text), '')
                  and p.created_at between :from and :to
            ), marked as (
                select n.*, case when n.created_at - lag(n.created_at) over (order by n.created_at, n.id)
                                      > interval '60 minutes' then 1 else 0 end as starts
                from nearby n
            ), numbered as (
                select m.*, sum(m.starts) over (order by m.created_at, m.id) as session from marked m
            )
            select id, created_at, head, model, starred_at, chapter, set_aside_at, question_name from numbered
            where session = (select session from numbered where id = :self)""";

    List<ThreadRow> conversation(long id, long workspaceId, String conversationId) {
        return threadRows(CONVERSATION_ROWS, Map.of("ws", workspaceId, "conversation", conversationId), id);
    }

    List<ThreadRow> session(long id, long workspaceId, String source, OffsetDateTime at) {
        return threadRows(SESSION_ROWS, sessionParams(workspaceId, source, at), id);
    }

    private static Map<String, Object> sessionParams(long workspaceId, String source, OffsetDateTime at) {
        return Map.of("ws", workspaceId, "source", source == null ? "" : source, "from", at.minusHours(24),
                "to", at.plusHours(24));
    }

    /** The rows of an exchange's whole thread: its conversation, or its session. */
    private static String threadSql(ThreadSeed seed) {
        return seed.conversationId() != null ? CONVERSATION_ROWS : SESSION_ROWS;
    }

    /** What {@link #threadSql(ThreadSeed)} needs, for the exchange {@code id}: a new map, so more can be added. */
    private static Map<String, Object> threadParams(long id, ThreadSeed seed) {
        Map<String, Object> params = new HashMap<>(seed.conversationId() != null
                ? Map.of("ws", seed.workspaceId(), "conversation", seed.conversationId())
                : sessionParams(seed.workspaceId(), seed.source(), seed.createdAt()));
        params.put("self", id);
        return params;
    }

    /**
     * Every exchange of this one's thread, oldest first: its conversation, or its session (only itself when it has
     * neither, nothing when it doesn't exist). Unlike the thread view, the whole thread however long.
     */
    List<Long> threadIds(long id) {
        return threadSeed(id).map(seed -> jdbc.sql("select id from (" + threadSql(seed)
                + ") t order by created_at, id").params(threadParams(id, seed)).query(Long.class).list())
                .orElse(List.of());
    }

    /** A whole thread: its size, its first and last times, its first exchange's AI tool and its workspace. */
    record ThreadSummary(int total, Instant startedAt, Instant lastAt, String source, String workspace) {
    }

    ThreadSummary threadSummary(long id, ThreadSeed seed) {
        String sql = """
                with thread as (
                    %s
                )
                select count(*) as total, min(t.created_at) as started_at, max(t.created_at) as last_at,
                       (array_agg(p.source order by t.created_at, t.id))[1] as source,
                       (select w.name from workspace w where w.id = :ws) as workspace
                from thread t join prompt_entry p on p.id = t.id""".formatted(threadSql(seed));
        return jdbc.sql(sql).params(threadParams(id, seed))
                .query((rs, n) -> new ThreadSummary(rs.getInt("total"), instant(rs, "started_at"),
                        instant(rs, "last_at"), rs.getString("source"), rs.getString("workspace")))
                .single();
    }

    /**
     * An exchange of a thread in full: its 1-based position, and its question and answer, each at most the
     * characters asked for, with how many characters each has in all.
     */
    record TurnRow(int position, long id, Instant createdAt, String model, Instant starredAt, String prompt,
            int promptLength, String response, int responseLength, String chapter, Instant setAsideAt,
            String questionName) {
    }

    /**
     * Up to {@code count} exchanges of this one's thread (all of it, however long) from the 1-based {@code start}
     * on, oldest first, their texts cut to {@code cap} characters.
     */
    List<TurnRow> threadTurns(long id, ThreadSeed seed, int start, int count, int cap) {
        return threadTurns(id, seed, "o.pos >= :edge order by o.pos", start, count, cap);
    }

    /**
     * Up to {@code count} exchanges of this one's thread just before the 1-based {@code before}, the nearest first,
     * their texts cut to {@code cap} characters.
     */
    List<TurnRow> threadTurnsBefore(long id, ThreadSeed seed, int before, int count, int cap) {
        return threadTurns(id, seed, "o.pos < :edge order by o.pos desc", before, count, cap);
    }

    private List<TurnRow> threadTurns(long id, ThreadSeed seed, String where, int edge, int count, int cap) {
        Map<String, Object> params = threadParams(id, seed);
        params.put("edge", edge);
        params.put("count", count);
        params.put("cap", cap);
        String sql = """
                with thread as (
                    %s
                ), ordered as (
                    select t.id, row_number() over (order by t.created_at, t.id) as pos from thread t
                )
                select o.pos, p.id, p.created_at, p.model, p.starred_at, p.chapter, p.set_aside_at, p.question_name,
                       left(p.prompt, :cap) as prompt, length(p.prompt) as prompt_length,
                       left(p.response, :cap) as response, length(p.response) as response_length
                from ordered o join prompt_entry p on p.id = o.id
                where %s
                limit :count""".formatted(threadSql(seed), where);
        return jdbc.sql(sql).params(params)
                .query((rs, n) -> new TurnRow(rs.getInt("pos"), rs.getLong("id"), instant(rs, "created_at"),
                        rs.getString("model"), optionalInstant(rs, "starred_at"), rs.getString("prompt"),
                        rs.getInt("prompt_length"), rs.getString("response"), rs.getInt("response_length"),
                        rs.getString("chapter"), optionalInstant(rs, "set_aside_at"), rs.getString("question_name")))
                .list();
    }

    /**
     * The questions of this one's thread (all of it, however long), oldest first, at most {@code most}, each with its
     * first words; with how many there are and where this one sits.
     */
    ConversationOutline threadOutline(long id, ThreadSeed seed, int most) {
        Map<String, Object> params = threadParams(id, seed);
        params.put("most", most);
        String sql = """
                with thread as (
                    %s
                ), ordered as (
                    select t.id, t.created_at, t.head, t.starred_at, t.chapter, t.set_aside_at, t.question_name,
                           row_number() over (order by t.created_at, t.id) as pos, count(*) over () as total
                    from thread t
                )
                select o.*, (select m.pos from ordered m where m.id = :self) as self
                from ordered o
                order by o.pos
                limit :most""".formatted(threadSql(seed));
        List<OutlineRow> rows = jdbc.sql(sql).params(params)
                .query((rs, n) -> new OutlineRow(new ConversationOutline.Entry(rs.getInt("pos"), rs.getLong("id"),
                        instant(rs, "created_at"), Text.preview(rs.getString("head"), THREAD_PREVIEW),
                        optionalInstant(rs, "starred_at"), rs.getString("chapter"),
                        optionalInstant(rs, "set_aside_at"), rs.getString("question_name")), rs.getInt("total"),
                        rs.getInt("self")))
                .list();
        return rows.isEmpty() ? new ConversationOutline(0, 0, List.of()) // deleted in the meantime
                : new ConversationOutline(rows.getFirst().total(), rows.getFirst().self(),
                        rows.stream().map(OutlineRow::entry).toList());
    }

    /** A question of an outline, with its thread's size and the place of the chat the outline was asked from. */
    private record OutlineRow(ConversationOutline.Entry entry, int total, int self) {
    }

    /**
     * How long this chat's thread has grown over every question and answer. Text all in English and code (as many
     * bytes as characters) is summed up in the database from its length alone; only other text comes here, to be
     * counted by kind (Postgres's regular expressions take most of a second for a long conversation in Cyrillic or
     * Chinese, this a few milliseconds).
     */
    ConversationSize threadSize(long id, ThreadSeed seed) {
        String sql = """
                with thread as (
                    %s
                ), texts as (
                    select x.t, char_length(x.t) as chars, octet_length(x.t) = char_length(x.t) as plain
                    from thread t join prompt_entry p on p.id = t.id
                    cross join lateral (values (p.prompt), (p.response)) as x(t)
                    where x.t is not null
                )
                select null as t, (select count(*) from thread) as questions,
                       coalesce(sum(chars) filter (where plain), 0) as plain_chars
                from texts
                union all
                select t, null, null from texts where not plain""".formatted(threadSql(seed));
        ConversationSize.Tally tally = new ConversationSize.Tally();
        int[] questions = {0};
        jdbc.sql(sql).params(threadParams(id, seed)).query(rs -> {
            String text = rs.getString("t");
            if (text != null) {
                tally.add(text);
            } else {
                questions[0] = rs.getInt("questions");
                tally.addAscii(rs.getLong("plain_chars"));
            }
        });
        return tally.size(questions[0]);
    }

    /**
     * Hides these chats from AI tools ({@code at} null: shows them again): all of them take the time the first of them
     * was hidden, else now. How many there were.
     */
    int hideFromAi(List<Long> ids, boolean hide) {
        String at = hide ? "coalesce((select min(ai_hidden_at) from prompt_entry where id = any(:ids)), now())"
                : "null";
        return jdbc.sql("update prompt_entry set ai_hidden_at = " + at + " where id = any(:ids)")
                .param("ids", ids.toArray(Long[]::new)).update();
    }

    /** When this chat was hidden from AI tools (its conversation), or empty. */
    Optional<java.time.Instant> aiHiddenAt(long id) {
        return jdbc.sql("select ai_hidden_at from prompt_entry where id = ? and ai_hidden_at is not null").param(id)
                .query((rs, n) -> instant(rs, "ai_hidden_at")).optional();
    }

    /**
     * Pins these chats for AI tools ({@code pin} false: unpins them): all of them take the time the first of them
     * was pinned, else now. How many there were.
     */
    int pinForAi(List<Long> ids, boolean pin) {
        String at = pin ? "coalesce((select min(ai_pinned_at) from prompt_entry where id = any(:ids)), now())"
                : "null";
        return jdbc.sql("update prompt_entry set ai_pinned_at = " + at + " where id = any(:ids)")
                .param("ids", ids.toArray(Long[]::new)).update();
    }

    /**
     * Pins these chats to the top ({@code pin} false: unpins them): all of them take the time the first of them was
     * pinned, else now, and its place in the Pinned list, else the top one (above every placed pin). Unpinned, they
     * keep no place: pinned again, they go on top. How many there were.
     */
    int pinToTop(List<Long> ids, boolean pin) {
        String set = pin ? """
                pin_rank = case when exists (select 1 from prompt_entry h where h.id = any(:ids)
                                                 and h.pinned_at is not null)
                                then (select min(h.pin_rank) from prompt_entry h where h.id = any(:ids)
                                          and h.pinned_at is not null)
                                else (select coalesce(min(h.pin_rank), 0) - 1 from prompt_entry h
                                      where h.pinned_at is not null) end,
                pinned_at = coalesce((select min(pinned_at) from prompt_entry where id = any(:ids)), now())"""
                : "pinned_at = null, pin_rank = null";
        return jdbc.sql("update prompt_entry set " + set + " where id = any(:ids)")
                .param("ids", ids.toArray(Long[]::new)).update();
    }

    /** When this chat was pinned to the top (its conversation), or empty. */
    Optional<java.time.Instant> pinnedAt(long id) {
        return jdbc.sql("select pinned_at from prompt_entry where id = ? and pinned_at is not null").param(id)
                .query((rs, n) -> instant(rs, "pinned_at")).optional();
    }

    /** When this chat was pinned for AI tools (its conversation), or empty. */
    Optional<java.time.Instant> aiPinnedAt(long id) {
        return jdbc.sql("select ai_pinned_at from prompt_entry where id = ? and ai_pinned_at is not null").param(id)
                .query((rs, n) -> instant(rs, "ai_pinned_at")).optional();
    }

    /**
     * The chats pinned for AI tools that AI tools may read (neither they nor their workspace hidden from them),
     * oldest first, at most {@code most}.
     */
    List<Long> pinnedForAi(int most) {
        return jdbc.sql("select p.id from prompt_entry p where p.ai_pinned_at is not null and "
                + com.kvn.promptstore.workspace.AiHidden.readableChat("p") + " order by p.created_at, p.id limit ?")
                .param(most).query(Long.class).list();
    }

    /**
     * An exchange of a thread as its words are read to split it into chapters: its 1-based position, how many the
     * thread has, the chapter that starts at it (null for most), and the start of its question and answer.
     */
    record TextRow(int position, long id, int total, String chapter, String prompt, String response) {
    }

    /**
     * The first {@code most} exchanges of this one's thread (its conversation, or its session), oldest first, their
     * question cut to {@code promptChars} characters and their answer to {@code responseChars}.
     */
    List<TextRow> threadTexts(long id, ThreadSeed seed, int most, int promptChars, int responseChars) {
        Map<String, Object> params = threadParams(id, seed);
        params.put("most", most);
        params.put("promptChars", promptChars);
        params.put("responseChars", responseChars);
        String sql = """
                with thread as (
                    %s
                ), ordered as (
                    select t.id, row_number() over (order by t.created_at, t.id) as pos, count(*) over () as total
                    from thread t
                )
                select o.pos, o.total, p.id, p.chapter, left(p.prompt, :promptChars) as prompt,
                       left(p.response, :responseChars) as response
                from ordered o join prompt_entry p on p.id = o.id
                where o.pos <= :most
                order by o.pos""".formatted(threadSql(seed));
        return jdbc.sql(sql).params(params)
                .query((rs, n) -> new TextRow(rs.getInt("pos"), rs.getLong("id"), rs.getInt("total"),
                        rs.getString("chapter"), rs.getString("prompt"), rs.getString("response")))
                .list();
    }

    /**
     * An exchange of a thread that has the words looked for: its 1-based position in the whole thread, whether its
     * answer has any of them, the start of the answer (for a snippet) and how many exchanges of the thread match.
     */
    record FoundRow(long id, int position, Instant createdAt, String head, Instant starredAt, boolean inAnswer,
            String answer, long matches) {
    }

    /**
     * The exchanges of this one's thread (its conversation, or its session: all of it, however long) that have every
     * term in the question or the answer, ignoring case, nothing in a term special; in the order they were asked, at
     * most {@code limit}.
     */
    List<FoundRow> findInThread(long id, ThreadSeed seed, List<String> terms, int limit) {
        Map<String, Object> params = threadParams(id, seed);
        params.put("limit", limit);
        StringBuilder where = new StringBuilder("true");
        StringBuilder inAnswer = new StringBuilder("false");
        for (int i = 0; i < terms.size(); i++) {
            params.put("t" + i, terms.get(i));
            where.append(" and (strpos(lower(p.prompt), lower(:t").append(i).append(")) > 0")
                    .append(" or strpos(lower(p.response), lower(:t").append(i).append(")) > 0)");
            inAnswer.append(" or strpos(lower(p.response), lower(:t").append(i).append(")) > 0");
        }
        String sql = """
                with thread as (
                    %s
                ), ordered as (
                    select t.id, row_number() over (order by t.created_at, t.id) as pos from thread t
                )
                select o.pos, p.id, p.created_at, left(p.prompt, 400) as head, p.starred_at,
                       (%s) as in_answer, left(p.response, %d) as answer, count(*) over () as matches
                from ordered o join prompt_entry p on p.id = o.id
                where %s
                order by o.pos
                limit :limit""".formatted(threadSql(seed), inAnswer, Snippets.SCAN_CAP + 1, where);
        return jdbc.sql(sql).params(params)
                .query((rs, n) -> new FoundRow(rs.getLong("id"), rs.getInt("pos"), instant(rs, "created_at"),
                        rs.getString("head"), optionalInstant(rs, "starred_at"), rs.getBoolean("in_answer"),
                        rs.getString("answer"), rs.getLong("matches")))
                .list();
    }

    private List<ThreadRow> threadRows(String rows, Map<String, Object> params, long id) {
        String sql = """
                with thread as (
                    %s
                ), ordered as (
                    select t.*, row_number() over (order by t.created_at, t.id) as pos, count(*) over () as total
                    from thread t
                ), mine as (
                    select pos from ordered where id = :self
                )
                select o.* from ordered o, mine
                where o.pos between mine.pos - %d and mine.pos + %d
                order by o.pos""".formatted(rows, THREAD_REACH, THREAD_REACH);
        Map<String, Object> all = new HashMap<>(params);
        all.put("self", id);
        return jdbc.sql(sql).params(all)
                .query((rs, n) -> new ThreadRow(new ThreadView.Item(rs.getLong("id"), instant(rs, "created_at"),
                        Text.preview(rs.getString("head"), THREAD_PREVIEW), rs.getString("model"),
                        optionalInstant(rs, "starred_at"), rs.getString("question_name")), rs.getInt("pos"),
                        rs.getInt("total")))
                .list();
    }

    /** The newest name of a conversation in a workspace, when one of its chats has a name. */
    Optional<String> conversationTitle(long workspaceId, String conversationId) {
        return jdbc.sql("""
                select conversation_title from prompt_entry
                where workspace_id = ? and conversation_id = ? and conversation_title is not null
                order by created_at desc, id desc
                limit 1""")
                .params(workspaceId, conversationId).query(String.class).optional();
    }

    /** Names the chats of the conversation in the workspace that have no name yet; a name already there stays. */
    void fillConversationTitles(long workspaceId, String conversationId, String title) {
        jdbc.sql("""
                update prompt_entry set conversation_title = ?
                where workspace_id = ? and conversation_id = ? and conversation_title is null""")
                .params(title, workspaceId, conversationId).update();
    }

    /** Names every chat of the conversation in the workspace (null: no name); how many. Not an edit of the chats. */
    int renameConversation(long workspaceId, String conversationId, String title) {
        return jdbc.sql("update prompt_entry set conversation_title = ? where workspace_id = ? and conversation_id = ?")
                .params(title, workspaceId, conversationId).update();
    }

    /**
     * Starts a chapter of that name at the exchange, or renames the one there (null: removes it); false when the
     * exchange doesn't exist. Not an edit of the chat.
     */
    boolean setChapter(long id, String name) {
        return jdbc.sql("update prompt_entry set chapter = ? where id = ?").params(name, id).update() == 1;
    }

    /**
     * Gives the question of the exchange its short name (null: takes it away); false when the exchange doesn't exist.
     * Not an edit of the chat.
     */
    boolean setQuestionName(long id, String name) {
        return jdbc.sql("update prompt_entry set question_name = ? where id = ?").params(name, id).update() == 1;
    }

    /** Sets the day to come back to the chat, or with null removes it; false when it doesn't exist. Not an edit. */
    boolean setReminder(long id, java.time.LocalDate on) {
        return jdbc.sql("update prompt_entry set remind_on = ? where id = ?").params(on, id).update() == 1;
    }

    /** How many chats with a reminder have every term, and how many of them are due by {@code today}. */
    record ReminderCounts(long total, long due) {
    }

    ReminderCounts reminderCounts(List<String> terms, java.time.LocalDate today) {
        String sql = "select count(*) as total, count(*) filter (where p.remind_on <= :today) as due"
                + " from prompt_entry p where p.remind_on is not null" + reminderTerms(terms);
        return bindTerms(jdbc.sql(sql), terms).param("today", today)
                .query((rs, row) -> new ReminderCounts(rs.getLong("total"), rs.getLong("due"))).single();
    }

    /**
     * The chats with a reminder that have every term, the oldest day first (the due ones lead), then the newest chat;
     * at most {@code limit}. The partial index of V20 finds them; the terms are read only in their text.
     */
    List<PromptSummary> reminders(List<String> terms, int limit) {
        String sql = """
                select p.id, p.workspace_id, w.name as workspace,
                       left(p.prompt, %d) as prompt_head, length(p.prompt) as prompt_len,
                       left(p.response, %d) as response_head, length(p.response) as response_len,
                       p.model, p.source, p.tags, p.created_at, p.updated_at, p.starred_at, p.conversation_title,
                       p.remind_on, p.ai_hidden_at, p.ai_pinned_at, null as score, null as prompt_snippet,
                       null as response_snippet
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where p.remind_on is not null%s
                order by p.remind_on, p.created_at desc, p.id desc
                limit :limit""".formatted(PromptService.PROMPT_PREVIEW + 1, PromptService.RESPONSE_PREVIEW + 1,
                reminderTerms(terms));
        return bindTerms(jdbc.sql(sql), terms).param("limit", limit).query((rs, row) -> mapSummary(rs)).list();
    }

    /** Each term must be in the question, the answer or the conversation's name, ignoring case; nothing is special. */
    private static String reminderTerms(List<String> terms) {
        StringBuilder sql = new StringBuilder();
        for (int i = 0; i < terms.size(); i++) {
            String t = "lower(:t" + i + ")";
            sql.append(" and (strpos(lower(p.prompt), ").append(t).append(") > 0")
                    .append(" or strpos(lower(p.response), ").append(t).append(") > 0")
                    .append(" or strpos(lower(coalesce(p.conversation_title, '')), ").append(t).append(") > 0)");
        }
        return sql.toString();
    }

    private static JdbcClient.StatementSpec bindTerms(JdbcClient.StatementSpec spec, List<String> terms) {
        JdbcClient.StatementSpec bound = spec;
        for (int i = 0; i < terms.size(); i++) {
            bound = bound.param("t" + i, terms.get(i));
        }
        return bound;
    }

    /**
     * Stars the exchange, keeping the first time if it already was one; empty when it doesn't exist. Not an edit. A new
     * star goes on top of the Starred list, or back to the place it had (a star given back after a slip); starring
     * again moves nothing.
     */
    Optional<java.time.Instant> star(long id) {
        return jdbc.sql("""
                update prompt_entry
                set star_rank = case when starred_at is null then coalesce(star_rank, %s) else star_rank end,
                    starred_at = coalesce(starred_at, now())
                where id = ? returning starred_at""".formatted(StarOrder.NEW_PLACE))
                .param(id).query((rs, n) -> instant(rs, "starred_at")).optional();
    }

    /** Removes the star; false when the exchange doesn't exist. Its place stays, for a star given back after a slip. */
    boolean unstar(long id) {
        return jdbc.sql("update prompt_entry set starred_at = null where id = ?").param(id).update() == 1;
    }

    /**
     * Sets the question aside, a detour of its conversation, keeping the first time if it already was; empty when the
     * exchange doesn't exist. Not an edit.
     */
    Optional<java.time.Instant> setAside(long id) {
        return jdbc.sql("update prompt_entry set set_aside_at = coalesce(set_aside_at, now()) where id = ? "
                        + "returning set_aside_at")
                .param(id).query((rs, n) -> instant(rs, "set_aside_at")).optional();
    }

    /** Brings the question back into its conversation's main line; false when the exchange doesn't exist. */
    boolean bringBack(long id) {
        return jdbc.sql("update prompt_entry set set_aside_at = null where id = ?").param(id).update() == 1;
    }

    List<String> models(Long workspaceId) {
        String where = workspaceId == null ? "" : " and workspace_id = ?";
        var spec = jdbc.sql("select distinct model from prompt_entry where model is not null" + where + " order by model");
        return (workspaceId == null ? spec : spec.param(workspaceId)).query(String.class).list();
    }

    List<Facets.TagCount> tagCounts(Long workspaceId) {
        String where = workspaceId == null ? "" : " where p.workspace_id = ?";
        var spec = jdbc.sql("select t.tag, count(*) as n from prompt_entry p cross join unnest(p.tags) as t(tag)" + where
                + " group by t.tag order by n desc, t.tag limit " + TAG_FACET_LIMIT);
        return (workspaceId == null ? spec : spec.param(workspaceId))
                .query((rs, row) -> new Facets.TagCount(rs.getString("tag"), rs.getLong("n"))).list();
    }

    static final int TAG_FACET_LIMIT = 200;

    /** The AI tools that saved chats (in one workspace), most chats first, then by id. Every chat has one. */
    List<Facets.SourceCount> sourceCounts(Long workspaceId) {
        String where = workspaceId == null ? "" : " where workspace_id = ?";
        var spec = jdbc.sql("select source, count(*) as n from prompt_entry" + where
                + " group by source order by n desc, source limit " + TAG_FACET_LIMIT);
        return (workspaceId == null ? spec : spec.param(workspaceId))
                .query((rs, row) -> new Facets.SourceCount(rs.getString("source"), rs.getLong("n"))).list();
    }

    /** True when the tsquery has no lexemes (stop words / punctuation only); errors count as empty → substring fallback. */
    boolean tsQueryIsEmpty(String function, String text) {
        String sql = switch (function) {
            case "websearch_to_tsquery" -> "select numnode(websearch_to_tsquery('english', ?)) = 0";
            case "to_tsquery" -> "select numnode(to_tsquery('english', ?)) = 0";
            default -> throw new IllegalArgumentException(function);
        };
        try {
            return jdbc.sql(sql).param(text).query(Boolean.class).single();
        } catch (DataAccessException e) {
            return true;
        }
    }

    void useFuzzyThreshold() {
        jdbc.sql("select set_config('pg_trgm.word_similarity_threshold', ?, true)")
                .param(TextSearchSql.FUZZY_THRESHOLD).query(String.class).single();
    }

    long count(TextSearchSql.Parts parts) {
        try {
            return jdbc.sql("select count(*) from prompt_entry p where " + parts.where())
                    .params(parts.params()).query(Long.class).single();
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    /** The first {@code limit} matches in the list's order: only what acting on them needs, no text. */
    List<MatchingChats.Item> matching(TextSearchSql.Parts parts, SortOrder sort, int limit) {
        String sql = """
                select p.id, p.workspace_id, p.starred_at is not null as starred, %s as score
                from prompt_entry p
                where %s
                order by %s
                limit :limit""".formatted(parts.scoreExpression(), parts.where(), parts.orderBy(sort));
        try {
            return jdbc.sql(sql).params(parts.params()).param("limit", limit)
                    .query((rs, row) -> new MatchingChats.Item(rs.getLong("id"), rs.getLong("workspace_id"),
                            rs.getBoolean("starred")))
                    .list();
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    /**
     * Matches per bucket: bucket {@code i} (1-based) holds {@code bounds[i-1] <= created_at < bounds[i]}. The bounds
     * come from Java so that they are the same instants the date filter uses (local midnights, also across DST).
     */
    Map<Integer, Long> countsBetween(TextSearchSql.Parts parts, List<Instant> bounds) {
        TextSearchSql.Parts within = parts
                .and("p.created_at >= :calFrom", "calFrom", bounds.getFirst().atOffset(ZoneOffset.UTC))
                .and("p.created_at < :calTo", "calTo", bounds.getLast().atOffset(ZoneOffset.UTC));
        Map<String, Object> params = new HashMap<>(within.params());
        params.put("calBounds", bounds.stream().map(Instant::toString).toArray(String[]::new));
        Map<Integer, Long> counts = new HashMap<>();
        try {
            jdbc.sql("select width_bucket(p.created_at, cast(:calBounds as timestamptz[])) as bucket, count(*) as n"
                    + " from prompt_entry p where " + within.where() + " group by bucket")
                    .params(params).query(rs -> {
                        counts.put(rs.getInt("bucket"), rs.getLong("n"));
                    });
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
        return counts;
    }

    /** When the newest match before {@code before} was saved, if there is one. */
    Optional<Instant> latestBefore(TextSearchSql.Parts parts, Instant before) {
        return edge("max", parts.and("p.created_at < :calEdge", "calEdge", before.atOffset(ZoneOffset.UTC)));
    }

    /** When the oldest match at or after {@code from} was saved, if there is one. */
    Optional<Instant> earliestFrom(TextSearchSql.Parts parts, Instant from) {
        return edge("min", parts.and("p.created_at >= :calEdge", "calEdge", from.atOffset(ZoneOffset.UTC)));
    }

    private Optional<Instant> edge(String function, TextSearchSql.Parts parts) {
        try {
            return jdbc.sql("select " + function + "(p.created_at) from prompt_entry p where " + parts.where())
                    .params(parts.params()).query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant);
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    /**
     * Page of results. Ids and scores are chosen first (CTE) so snippet work — ts_headline or the Java window over at
     * most the first {@value Snippets#SCAN_CAP} chars — only happens for the rows on the page.
     */
    List<PromptSummary> search(TextSearchSql.Parts parts, SortOrder sort, int limit, long offset) {
        boolean wantPrompt = parts.scope() != SearchScope.RESPONSE;
        boolean wantResponse = parts.scope() != SearchScope.PROMPT;
        String promptSnippet = "null";
        String responseSnippet = "null";
        Map<String, Object> params = new HashMap<>(parts.params());
        switch (parts.snippets()) {
            case HEADLINE -> {
                // the text as it is: PromptService gives the pictures in the snippets their words, under a deadline
                String headline = "ts_headline('english', left(%s, " + Snippets.SCAN_CAP + "), " + parts.tsquery()
                        + ", :hlopts)";
                promptSnippet = wantPrompt ? headline.formatted("p.prompt") : "null";
                responseSnippet = wantResponse ? headline.formatted("p.response") : "null";
                params.put("hlopts", TextSearchSql.HEADLINE_OPTIONS);
            }
            case WINDOW -> {
                promptSnippet = wantPrompt ? "left(p.prompt, " + Snippets.SCAN_CAP + ")" : "null";
                responseSnippet = wantResponse ? "left(p.response, " + Snippets.SCAN_CAP + ")" : "null";
            }
            case NONE -> {
            }
        }
        String sql = """
                with page as (
                    select p.id, %s as score
                    from prompt_entry p
                    where %s
                    order by %s
                    limit :limit offset :offset
                )
                select p.id, p.workspace_id, w.name as workspace,
                       left(p.prompt, %d) as prompt_head, length(p.prompt) as prompt_len,
                       left(p.response, %d) as response_head, length(p.response) as response_len,
                       p.model, p.source, p.tags, p.created_at, p.updated_at, p.starred_at, p.conversation_title,
                       p.remind_on, p.ai_hidden_at, p.ai_pinned_at, page.score as score,
                       %s as prompt_snippet, %s as response_snippet
                from page join prompt_entry p on p.id = page.id join workspace w on w.id = p.workspace_id
                order by %s""".formatted(parts.scoreExpression(), parts.where(), parts.orderBy(sort),
                PromptService.PROMPT_PREVIEW + 1, PromptService.RESPONSE_PREVIEW + 1, promptSnippet, responseSnippet,
                parts.orderBy(sort));
        params.put("limit", limit);
        params.put("offset", offset);
        try {
            return jdbc.sql(sql).params(params).query((rs, row) -> mapSummary(rs)).list();
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    private static PromptSummary mapSummary(ResultSet rs) throws SQLException {
        double rawScore = rs.getDouble("score");
        Double score = rs.wasNull() ? null : rawScore;
        // WINDOW mode: these hold the raw scan text; PromptService builds the windows after the connection is released
        String promptSnippet = rs.getString("prompt_snippet");
        String responseSnippet = rs.getString("response_snippet");
        return new PromptSummary(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"),
                Text.preview(rs.getString("prompt_head"), PromptService.PROMPT_PREVIEW),
                Text.preview(rs.getString("response_head"), PromptService.RESPONSE_PREVIEW),
                rs.getInt("prompt_len"), rs.getInt("response_len"), rs.getString("model"), rs.getString("source"),
                tags(rs), instant(rs, "created_at"), instant(rs, "updated_at"), score, promptSnippet, responseSnippet,
                optionalInstant(rs, "starred_at"), null, rs.getString("conversation_title"),
                rs.getObject("remind_on", java.time.LocalDate.class), optionalInstant(rs, "ai_hidden_at"),
                optionalInstant(rs, "ai_pinned_at"));
    }

    /**
     * What's inside each of these chats (a page of results): one statement, reading the chats' code blocks,
     * highlights and text. Chats that don't exist are left out.
     */
    Map<Long, PromptSummary.Contents> contents(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String sql = """
                select p.id,
                       (select count(*) from code_block cb where cb.prompt_id = p.id) as code_blocks,
                       array(select cb.language from code_block cb where cb.prompt_id = p.id and cb.language <> 'text'
                             group by cb.language order by count(*) desc, min(cb.position)
                             limit %d) as languages,
                       (select count(*) from highlight hl where hl.prompt_id = p.id) as highlights,
                       %s as images, %s as videos, %s as audio
                from prompt_entry p
                where p.id = any(cast(:ids as bigint[]))""".formatted(PromptSummary.Contents.LANGUAGES,
                ChatContents.count(ContentKind.IMAGE, "p"), ChatContents.count(ContentKind.VIDEO, "p"),
                ChatContents.count(ContentKind.AUDIO, "p"));
        Map<Long, PromptSummary.Contents> found = new HashMap<>();
        jdbc.sql(sql).param("ids", ids.toArray(Long[]::new)).query(rs -> {
            Array languages = rs.getArray("languages");
            found.put(rs.getLong("id"), new PromptSummary.Contents(rs.getInt("code_blocks"),
                    languages == null ? List.of() : List.of((String[]) languages.getArray()), rs.getInt("images"),
                    rs.getInt("videos"), rs.getInt("audio"), rs.getInt("highlights")));
        });
        return found;
    }

    /** How many chats (of one workspace, or all) hold each kind of content: the counts beside the "Contains" filter. */
    Facets.ContentCounts contentCounts(Long workspaceId) {
        var spec = jdbc.sql(contentCountsSql(workspaceId != null));
        return (workspaceId == null ? spec : spec.param("ws", workspaceId))
                .query((rs, row) -> new Facets.ContentCounts(rs.getLong("code"), rs.getLong("image"),
                        rs.getLong("video"), rs.getLong("audio"), rs.getLong("highlight")))
                .single();
    }

    /**
     * The statement behind {@link #contentCounts} ({@code :ws} when for one workspace). The media are matched only in
     * the chats the trigram indexes find holding a file address: matching every chat would read all of their text.
     */
    static String contentCountsSql(boolean oneWorkspace) {
        String ws = oneWorkspace ? "p.workspace_id = :ws and " : "";
        return "select (select count(*) from prompt_entry p where " + ws
                + ChatContents.condition(ContentKind.CODE, "p") + ") as code, "
                + "(select count(*) from prompt_entry p where " + ws + ChatContents.condition(ContentKind.HIGHLIGHT, "p")
                + ") as highlight, media.image, media.video, media.audio "
                + "from (select count(*) filter (where " + ChatContents.shows(ContentKind.IMAGE, "p") + ") as image, "
                + "count(*) filter (where " + ChatContents.shows(ContentKind.VIDEO, "p") + ") as video, "
                + "count(*) filter (where " + ChatContents.shows(ContentKind.AUDIO, "p") + ") as audio "
                + "from prompt_entry p where " + ws + ChatContents.mayHoldMedia("p") + ") media";
    }

    static PromptEntry mapEntry(ResultSet rs, int row) throws SQLException {
        return new PromptEntry(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"),
                rs.getString("prompt"), rs.getString("response"), rs.getString("model"), rs.getString("source"),
                rs.getString("conversation_id"), tags(rs), instant(rs, "created_at"), instant(rs, "updated_at"),
                optionalInstant(rs, "starred_at"), rs.getString("conversation_title"), rs.getString("chapter"),
                rs.getObject("remind_on", java.time.LocalDate.class), optionalInstant(rs, "set_aside_at"),
                optionalInstant(rs, "ai_hidden_at"), optionalInstant(rs, "ai_pinned_at"),
                rs.getString("question_name"), optionalInstant(rs, "pinned_at"));
    }

    static List<String> tags(ResultSet rs) throws SQLException {
        Array array = rs.getArray("tags");
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    static java.time.Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    static java.time.Instant optionalInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
