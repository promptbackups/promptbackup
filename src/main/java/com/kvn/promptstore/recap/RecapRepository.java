package com.kvn.promptstore.recap;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.Text;

/**
 * The year's numbers, read from the chats on this PC. Every query takes the chats created in {@code [from, to)}, of
 * one workspace when one is given; the indexes on created_at (with or without the workspace) find them.
 */
@Repository
class RecapRepository {

    private final JdbcClient jdbc;

    RecapRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The chats of {@code [from, to)} (of workspace {@code ws} when not null): a where clause and its values. */
    record Span(Instant from, Instant to, Long ws) {

        String where() {
            return "p.created_at >= :from and p.created_at < :to" + (ws == null ? "" : " and p.workspace_id = :ws");
        }

        Map<String, Object> params() {
            Map<String, Object> params = new java.util.HashMap<>();
            params.put("from", from.atOffset(ZoneOffset.UTC));
            params.put("to", to.atOffset(ZoneOffset.UTC));
            if (ws != null) {
                params.put("ws", ws);
            }
            return params;
        }
    }

    /** When each chat was created. */
    List<Instant> times(Span span) {
        List<Instant> times = new ArrayList<>();
        jdbc.sql("select p.created_at from prompt_entry p where " + span.where()).params(span.params())
                .query(rs -> {
                    times.add(rs.getObject(1, OffsetDateTime.class).toInstant());
                });
        return times;
    }

    long count(Span span) {
        return jdbc.sql("select count(*) from prompt_entry p where " + span.where()).params(span.params())
                .query(Long.class).single();
    }

    /** The newest chat before {@code before}, or the oldest from {@code from} on (of workspace {@code ws}). */
    Optional<Instant> latestBefore(Instant before, Long ws) {
        return edge("select max(p.created_at) from prompt_entry p where p.created_at < :at", before, ws);
    }

    Optional<Instant> earliestFrom(Instant from, Long ws) {
        return edge("select min(p.created_at) from prompt_entry p where p.created_at >= :at", from, ws);
    }

    private Optional<Instant> edge(String sql, Instant at, Long ws) {
        var spec = jdbc.sql(sql + (ws == null ? "" : " and p.workspace_id = :ws")).param("at", at.atOffset(ZoneOffset.UTC));
        if (ws != null) {
            spec = spec.param("ws", ws);
        }
        return spec.query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant); // max/min of none: null
    }

    /**
     * Chats per value of {@code column} (one of ours, never a request's text; nulls left out), most first, then A to
     * Z; at most {@code limit} rows when it is not null.
     */
    List<Recap.Count> countsBy(Span span, String column, Integer limit) {
        return jdbc.sql("select " + column + " as name, count(*) as n from prompt_entry p where " + span.where()
                + " and " + column + " is not null group by " + column + " order by n desc, " + column
                + (limit == null ? "" : " limit " + limit)).params(span.params())
                .query((rs, row) -> new Recap.Count(rs.getString("name"), rs.getLong("n"))).list();
    }

    List<Recap.WorkspaceCount> workspaces(Span span) {
        return jdbc.sql("select w.id, w.name, count(*) as n from prompt_entry p join workspace w on w.id = p.workspace_id"
                + " where " + span.where() + " group by w.id, w.name order by n desc, w.name").params(span.params())
                .query((rs, row) -> new Recap.WorkspaceCount(rs.getLong("id"), rs.getString("name"), rs.getLong("n")))
                .list();
    }

    List<Recap.Count> topics(Span span, int limit) {
        return jdbc.sql("select t.tag as name, count(*) as n from prompt_entry p cross join unnest(p.tags) as t(tag)"
                + " where " + span.where() + " group by t.tag order by n desc, t.tag limit " + limit)
                .params(span.params())
                .query((rs, row) -> new Recap.Count(rs.getString("name"), rs.getLong("n"))).list();
    }

    long codeBlocks(Span span) {
        return jdbc.sql("select count(*) from code_block c join prompt_entry p on p.id = c.prompt_id where "
                + span.where()).params(span.params()).query(Long.class).single();
    }

    /** Code blocks per language, without plain text, most first. */
    List<Recap.Count> languages(Span span) {
        return jdbc.sql("select c.language as name, count(*) as n from code_block c join prompt_entry p"
                + " on p.id = c.prompt_id where " + span.where() + " and c.language <> 'text'"
                + " group by c.language order by n desc, c.language").params(span.params())
                .query((rs, row) -> new Recap.Count(rs.getString("name"), rs.getLong("n"))).list();
    }

    long starred(Span span) {
        return jdbc.sql("select count(*) from prompt_entry p where " + span.where() + " and p.starred_at is not null")
                .params(span.params()).query(Long.class).single();
    }

    long highlights(Span span) {
        return jdbc.sql("select count(*) from highlight h join prompt_entry p on p.id = h.prompt_id where "
                + span.where()).params(span.params()).query(Long.class).single();
    }

    Optional<Recap.Chat> first(Span span) {
        return jdbc.sql("select p.id, left(p.prompt, " + (PromptService.PROMPT_PREVIEW + 1) + ") as prompt, p.created_at"
                + " from prompt_entry p where " + span.where() + " order by p.created_at, p.id limit 1")
                .params(span.params())
                .query((rs, row) -> new Recap.Chat(rs.getLong("id"),
                        Text.preview(rs.getString("prompt"), PromptService.PROMPT_PREVIEW),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /**
     * The question asked most often (at least twice): the same characters besides white space, whatever the case, as
     * PromptRepository.SAME_QUESTION finds them, and at least {@link PromptService#SAME_QUESTION_MIN} of them. Equal
     * counts: the one asked last. The subquery's {@code offset 0} keeps it from being merged into the outer query, so
     * each question is cleaned once, not once per use.
     */
    Optional<Recap.Asked> mostAsked(Span span) {
        String sql = """
                select e.id, left(e.prompt, %d) as prompt, q.times
                from (
                    select (array_agg(s.id order by s.created_at desc, s.id desc))[1] as id, count(*) as times,
                           max(s.created_at) as last
                    from (
                        select p.id, p.created_at, regexp_replace(p.prompt, '\\s+', '', 'g') as question
                        from prompt_entry p where %s
                        offset 0
                    ) s
                    where char_length(s.question) >= :min
                    group by md5(lower(s.question))
                    having count(*) >= 2
                    order by times desc, last desc
                    limit 1
                ) q join prompt_entry e on e.id = q.id""".formatted(PromptService.PROMPT_PREVIEW + 1, span.where());
        Map<String, Object> params = span.params();
        params.put("min", PromptService.SAME_QUESTION_MIN);
        return jdbc.sql(sql).params(params)
                .query((rs, row) -> new Recap.Asked(rs.getLong("id"),
                        Text.preview(rs.getString("prompt"), PromptService.PROMPT_PREVIEW), rs.getLong("times")))
                .optional();
    }
}
