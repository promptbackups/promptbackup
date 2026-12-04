package com.kvn.promptstore.notebook;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class NotebookRepository {

    private static final String SELECT = """
            select nb.id, nb.workspace_id, w.name as workspace, nb.name, nb.created_at, nb.updated_at,
                   (select count(*) from note n where n.notebook_id = nb.id) as note_count
            from notebook nb join workspace w on w.id = nb.workspace_id
            """;

    private final JdbcClient jdbc;

    NotebookRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Notebook> findAll(Long workspaceId) {
        if (workspaceId == null) {
            return jdbc.sql(SELECT + " order by lower(w.name), lower(nb.name)").query(NotebookRepository::map).list();
        }
        return jdbc.sql(SELECT + " where nb.workspace_id = ? order by lower(nb.name)").param(workspaceId)
                .query(NotebookRepository::map).list();
    }

    Optional<Notebook> findById(long id) {
        return jdbc.sql(SELECT + " where nb.id = ?").param(id).query(NotebookRepository::map).optional();
    }

    Optional<Notebook> findByName(long workspaceId, String name) {
        return jdbc.sql(SELECT + " where nb.workspace_id = ? and lower(nb.name) = lower(?)").params(workspaceId, name)
                .query(NotebookRepository::map).optional();
    }

    long insert(long workspaceId, String name) {
        return jdbc.sql("insert into notebook(workspace_id, name) values (?, ?) returning id").params(workspaceId, name)
                .query(Long.class).single();
    }

    int rename(long id, String name) {
        return jdbc.sql("update notebook set name = ?, updated_at = now() where id = ?").params(name, id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from notebook where id = ?").param(id).update();
    }

    private static Notebook map(ResultSet rs, int row) throws SQLException {
        return new Notebook(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"), rs.getString("name"),
                rs.getLong("note_count"), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
