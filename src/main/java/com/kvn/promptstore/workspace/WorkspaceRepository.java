package com.kvn.promptstore.workspace;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class WorkspaceRepository {

    private static final String COUNTS = """
            select w.id, w.name, w.description, w.path, w.created_at, w.archived_at, w.ai_hidden_at, w.color,
                   (select count(*) from prompt_entry p where p.workspace_id = w.id) as prompt_count,
                   (select count(*) from note n where n.workspace_id = w.id) as note_count,
                   (select count(*) from prompt_entry p where p.workspace_id = w.id and p.starred_at is not null)
                       as starred_count""";

    /**
     * One workspace. Saving an answer looks its workspace up, so its code blocks aren't counted here: that join costs
     * tens of milliseconds in a large workspace.
     */
    private static final String SELECT = COUNTS + """
            , null::bigint as code_count, null::bigint as highlight_count
            from workspace w
            """;

    /** Every workspace, the code blocks and the highlights of all of them counted in one pass each. */
    private static final String LIST = COUNTS + """
            , coalesce(c.n, 0) as code_count, coalesce(hl.n, 0) as highlight_count
            from workspace w
            left join (select p.workspace_id, count(*) as n from code_block cb join prompt_entry p on p.id = cb.prompt_id
                       group by p.workspace_id) c on c.workspace_id = w.id
            left join (select p.workspace_id, count(*) as n from highlight h join prompt_entry p on p.id = h.prompt_id
                       group by p.workspace_id) hl on hl.workspace_id = w.id
            """;

    private final JdbcClient jdbc;

    WorkspaceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Workspace> findAll() {
        // by name in any case, the numbers in a name in number order ("course 9" before "course 10")
        return jdbc.sql(LIST + " order by pb_natural_key(w.name), lower(w.name), w.id").query(WorkspaceRepository::map)
                .list();
    }

    Optional<Workspace> findById(long id) {
        return jdbc.sql(SELECT + " where w.id = ?").param(id).query(WorkspaceRepository::map).optional();
    }

    Optional<Workspace> findByName(String name) {
        return jdbc.sql(SELECT + " where lower(w.name) = lower(?)").param(name).query(WorkspaceRepository::map).optional();
    }

    long insert(String name, String description, String path) {
        return jdbc.sql("insert into workspace(name, description, path) values (?, ?, ?) returning id")
                .params(name, description, path).query(Long.class).single();
    }

    /** Inserts unless a workspace with this name (case-insensitively) exists or is being created concurrently. */
    java.util.Optional<Long> insertIfAbsent(String name, String path) {
        return jdbc.sql("insert into workspace(name, path) values (?, ?) on conflict ((lower(name))) do nothing returning id")
                .params(name, path).query(Long.class).optional();
    }

    int update(long id, String name, String description, String path) {
        return jdbc.sql("update workspace set name = ?, description = ?, path = nullif(coalesce(?, path), '') where id = ?")
                .params(name, description, path, id).update();
    }

    /** Sets the path only when the workspace has none yet. */
    void fillPathIfMissing(long id, String path) {
        jdbc.sql("update workspace set path = ? where id = ? and (path is null or path = '')").params(path, id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from workspace where id = ?").param(id).update();
    }

    /** Archives it, keeping the first time when it already is. */
    void archive(long id) {
        jdbc.sql("update workspace set archived_at = coalesce(archived_at, now()) where id = ?").param(id).update();
    }

    /** Puts it back in the list. */
    void restore(long id) {
        jdbc.sql("update workspace set archived_at = null where id = ?").param(id).update();
    }

    /** Back in the list if it was archived; a workspace in the list isn't written to. */
    void bringBack(long id) {
        jdbc.sql("update workspace set archived_at = null where id = ? and archived_at is not null").param(id).update();
    }

    /** Hides it from AI tools, keeping the first time when it already is. */
    void hideFromAi(long id) {
        jdbc.sql("update workspace set ai_hidden_at = coalesce(ai_hidden_at, now()) where id = ?").param(id).update();
    }

    /** AI tools read it again. */
    void showToAi(long id) {
        jdbc.sql("update workspace set ai_hidden_at = null where id = ?").param(id).update();
    }

    /** Its colour, or none ({@code null}). */
    void color(long id, String color) {
        jdbc.sql("update workspace set color = ? where id = ?").param(color).param(id).update();
    }

    private static Workspace map(ResultSet rs, int row) throws SQLException {
        return new Workspace(rs.getLong("id"), rs.getString("name"), rs.getString("description"), rs.getString("path"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getLong("prompt_count"), rs.getLong("note_count"), rs.getLong("starred_count"),
                rs.getObject("code_count", Long.class), rs.getObject("highlight_count", Long.class),
                instant(rs.getObject("archived_at", OffsetDateTime.class)),
                instant(rs.getObject("ai_hidden_at", OffsetDateTime.class)), rs.getString("color"));
    }

    private static Instant instant(OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
