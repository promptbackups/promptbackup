package com.kvn.promptstore.savedsearch;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class SavedSearchRepository {

    private static final String SELECT = """
            select s.id, s.name, s.target, s.workspace_id, w.name as workspace, s.notebook_id, nb.name as notebook, s.q,
                   s.mode, s.scope, s.sort, s.model, s.tags, s.date_from, s.date_to, s.starred, s.content_kinds,
                   s.source, s.created_at
            from saved_search s
            left join workspace w on w.id = s.workspace_id
            left join notebook nb on nb.id = s.notebook_id
            """;

    private final JdbcClient jdbc;

    SavedSearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<SavedSearch> findAll() {
        return jdbc.sql(SELECT + " order by lower(s.name), s.id").query(SavedSearchRepository::map).list();
    }

    Optional<SavedSearch> findById(long id) {
        return jdbc.sql(SELECT + " where s.id = ?").param(id).query(SavedSearchRepository::map).optional();
    }

    Optional<SavedSearch> findByName(String name) {
        return jdbc.sql(SELECT + " where lower(s.name) = lower(?)").param(name).query(SavedSearchRepository::map)
                .optional();
    }

    long count() {
        return jdbc.sql("select count(*) from saved_search").query(Long.class).single();
    }

    /** The new id, or empty when a saved search with this name (ignoring case) exists. */
    Optional<Long> insert(SavedSearchValues v, Instant createdAt) {
        return jdbc.sql("""
                insert into saved_search(name, target, workspace_id, notebook_id, q, mode, scope, sort, model, tags,
                                         date_from, date_to, starred, content_kinds, source, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], cast(? as date), cast(? as date), ?, ?::text[], ?,
                        coalesce(cast(? as timestamptz), now()))
                on conflict ((lower(name))) do nothing
                returning id""")
                .params(v.name(), v.view(), v.workspaceId(), v.notebookId(), v.q(), v.mode(), v.scope(), v.sort(),
                        v.model(), v.tags().toArray(String[]::new), v.from(), v.to(), v.starred(),
                        v.contains().toArray(String[]::new), v.source(),
                        createdAt == null ? null : createdAt.atOffset(ZoneOffset.UTC))
                .query(Long.class).optional();
    }

    int rename(long id, String name) {
        return jdbc.sql("update saved_search set name = ? where id = ?").params(name, id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from saved_search where id = ?").param(id).update();
    }

    private static SavedSearch map(ResultSet rs, int row) throws SQLException {
        Array tags = rs.getArray("tags");
        Array contains = rs.getArray("content_kinds");
        LocalDate from = rs.getObject("date_from", LocalDate.class);
        LocalDate to = rs.getObject("date_to", LocalDate.class);
        return new SavedSearch(rs.getLong("id"), rs.getString("name"), rs.getString("target"),
                rs.getObject("workspace_id", Long.class), rs.getString("workspace"),
                rs.getObject("notebook_id", Long.class), rs.getString("notebook"), rs.getString("q"),
                rs.getString("mode"), rs.getString("scope"), rs.getString("sort"), rs.getString("model"),
                tags == null ? List.of() : List.of((String[]) tags.getArray()), from == null ? null : from.toString(),
                to == null ? null : to.toString(), rs.getBoolean("starred"),
                contains == null ? List.of() : List.of((String[]) contains.getArray()), rs.getString("source"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
