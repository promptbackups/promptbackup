package com.kvn.promptstore.template;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TemplateRepository {

    private static final String SELECT = "select id, name, command, body, created_at, updated_at from prompt_template";

    private final JdbcClient jdbc;

    TemplateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<PromptTemplate> findAll() {
        return jdbc.sql(SELECT + " order by lower(name), id").query(TemplateRepository::map).list();
    }

    Optional<PromptTemplate> findById(long id) {
        return jdbc.sql(SELECT + " where id = ?").param(id).query(TemplateRepository::map).optional();
    }

    Optional<PromptTemplate> findByCommand(String command) {
        return jdbc.sql(SELECT + " where command = ?").param(command).query(TemplateRepository::map).optional();
    }

    long count() {
        return jdbc.sql("select count(*) from prompt_template").query(Long.class).single();
    }

    /** The new id, or empty when a template already has this command. Null times mean now. */
    Optional<Long> insert(String name, String command, String body, Instant createdAt, Instant updatedAt) {
        return jdbc.sql("""
                insert into prompt_template(name, command, body, created_at, updated_at)
                values (?, ?, ?, coalesce(cast(? as timestamptz), now()), coalesce(cast(? as timestamptz), now()))
                on conflict (command) do nothing
                returning id""")
                .params(name, command, body, odt(createdAt), odt(updatedAt))
                .query(Long.class).optional();
    }

    int update(long id, String name, String command, String body) {
        return jdbc.sql("update prompt_template set name = ?, command = ?, body = ?, updated_at = now() where id = ?")
                .params(name, command, body, id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from prompt_template where id = ?").param(id).update();
    }

    private static OffsetDateTime odt(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static PromptTemplate map(ResultSet rs, int row) throws SQLException {
        String body = rs.getString("body");
        return new PromptTemplate(rs.getLong("id"), rs.getString("name"), rs.getString("command"), body,
                Placeholders.fields(body), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
