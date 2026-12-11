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
            select w.id, w.name, w.description, w.path, w.created_at, w.archived_at, w.ai_hidden_at, w.color, w.list_rank,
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

    /**
     * The user's order: by place, then (no place: no order of one's own) by name in any case, the numbers in a name in
     * number order ("course 9" before "course 10").
     */
    private static final String ORDER = "w.list_rank nulls last, pb_natural_key(w.name), lower(w.name), w.id";

    /** The place after the last one, or none while the workspaces have no order of their own. */
    private static final String NEXT_PLACE = "(select max(list_rank) + 1 from workspace)";

    List<Workspace> findAll() {
        return jdbc.sql(LIST + " order by " + ORDER).query(WorkspaceRepository::map).list();
    }

    /** Every workspace's id in the user's order, each row locked until the transaction ends. */
    List<Long> lockIdsInOrder() {
        return jdbc.sql("select w.id from workspace w order by " + ORDER + " for update").query(Long.class).list();
    }

    /** Places 1, 2, 3 ... in this order, writing only the places that change. */
    void place(List<Long> ids) {
        Long[] places = java.util.stream.LongStream.rangeClosed(1, ids.size()).boxed().toArray(Long[]::new);
        jdbc.sql("""
                update workspace w set list_rank = v.place
                from unnest(cast(:ids as bigint[]), cast(:places as bigint[])) as v(id, place)
                where w.id = v.id and w.list_rank is distinct from v.place""")
                .param("ids", ids.toArray(Long[]::new)).param("places", places).update();
    }

    /** These go after every other workspace, in this order. */
    void placeAtTheEnd(List<Long> ids) {
        Long[] list = ids.toArray(Long[]::new);
        jdbc.sql("""
                update workspace w set list_rank = top.place + v.n
                from unnest(cast(:ids as bigint[])) with ordinality as v(id, n),
                     (select coalesce(max(list_rank), 0) as place from workspace
                      where not (id = any(cast(:ids as bigint[])))) top
                where w.id = v.id""").param("ids", list).update();
    }

    /** Its place, or none. */
    void place(long id, Long place) {
        jdbc.sql("update workspace set list_rank = cast(? as bigint) where id = ?").param(place).param(id).update();
    }

    /** No order of one's own any more: listed by name. */
    void clearPlaces() {
        jdbc.sql("update workspace set list_rank = null where list_rank is not null").update();
    }

    /** Whether the workspaces are in an order of one's own. */
    boolean inOwnOrder() {
        return jdbc.sql("select exists (select 1 from workspace where list_rank is not null)").query(Boolean.class)
                .single();
    }

    long count() {
        return jdbc.sql("select count(*) from workspace").query(Long.class).single();
    }

    Optional<Workspace> findById(long id) {
        return jdbc.sql(SELECT + " where w.id = ?").param(id).query(WorkspaceRepository::map).optional();
    }

    Optional<Workspace> findByName(String name) {
        return jdbc.sql(SELECT + " where lower(w.name) = lower(?)").param(name).query(WorkspaceRepository::map).optional();
    }

    /** A new workspace: at the end of the user's order, if there is one. */
    long insert(String name, String description, String path) {
        return jdbc.sql("insert into workspace(name, description, path, list_rank) values (?, ?, ?, " + NEXT_PLACE
                + ") returning id").params(name, description, path).query(Long.class).single();
    }

    /**
     * Inserts unless a workspace with this name (case-insensitively) exists or is being created concurrently; at the
     * end of the user's order, if there is one.
     */
    java.util.Optional<Long> insertIfAbsent(String name, String path) {
        return jdbc.sql("insert into workspace(name, path, list_rank) values (?, ?, " + NEXT_PLACE
                + ") on conflict ((lower(name))) do nothing returning id")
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
                instant(rs.getObject("ai_hidden_at", OffsetDateTime.class)), rs.getString("color"),
                rs.getObject("list_rank", Long.class));
    }

    private static Instant instant(OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
