package com.kvn.promptstore.template;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TemplateRepository {

    private static final String SELECT = "select id, name, command, body, created_at, updated_at, description, tags, "
            + "starred_at, use_count, last_used_at from prompt_template";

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

    /** What a new or restored template starts with besides its name, command and text; null times mean now. */
    record Extras(String description, List<String> tags, Instant createdAt, Instant updatedAt, Instant starredAt,
            int useCount, Instant lastUsedAt) {
    }

    /** The new id, or empty when a template already has this command. */
    Optional<Long> insert(String name, String command, String body, Extras extras) {
        return jdbc.sql("""
                insert into prompt_template(name, command, body, created_at, updated_at, description, tags, starred_at,
                                            use_count, last_used_at)
                values (?, ?, ?, coalesce(cast(? as timestamptz), now()), coalesce(cast(? as timestamptz), now()), ?,
                        ?::text[], cast(? as timestamptz), ?, cast(? as timestamptz))
                on conflict (command) do nothing
                returning id""")
                .params(name, command, body, odt(extras.createdAt()), odt(extras.updatedAt()), extras.description(),
                        extras.tags().toArray(String[]::new), odt(extras.starredAt()), extras.useCount(),
                        odt(extras.lastUsedAt()))
                .query(Long.class).optional();
    }

    int update(long id, String name, String command, String body, String description, List<String> tags) {
        return jdbc.sql("""
                update prompt_template set name = ?, command = ?, body = ?, description = ?, tags = ?::text[],
                       updated_at = now()
                where id = ?""")
                .params(name, command, body, description, tags.toArray(String[]::new), id).update();
    }

    int delete(long id) {
        return jdbc.sql("delete from prompt_template where id = ?").param(id).update();
    }

    /** Stars it; starring again keeps the first time. */
    int star(long id) {
        return jdbc.sql("update prompt_template set starred_at = coalesce(starred_at, now()) where id = ?").param(id)
                .update();
    }

    int unstar(long id) {
        return jdbc.sql("update prompt_template set starred_at = null where id = ?").param(id).update();
    }

    /**
     * One more use, now: not an edit, so updated_at stays. The count stops at {@code most} (it never overflows); the
     * new count and time, or empty when there is no such template.
     */
    Optional<TemplateUses> used(long id, int most) {
        return jdbc.sql("""
                update prompt_template set use_count = least(use_count::bigint + 1, ?), last_used_at = now()
                where id = ?
                returning use_count, last_used_at""")
                .params(most, id)
                .query((rs, n) -> new TemplateUses(rs.getInt("use_count"), instant(rs, "last_used_at"))).optional();
    }

    private static OffsetDateTime odt(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static PromptTemplate map(ResultSet rs, int row) throws SQLException {
        String body = rs.getString("body");
        Array tags = rs.getArray("tags");
        return new PromptTemplate(rs.getLong("id"), rs.getString("name"), rs.getString("command"), body,
                Placeholders.fields(body), instant(rs, "created_at"), instant(rs, "updated_at"),
                rs.getString("description"), tags == null ? List.of()
                        : Arrays.stream((String[]) tags.getArray()).filter(Objects::nonNull).toList(), // none: by hand
                instant(rs, "starred_at"), rs.getInt("use_count"), instant(rs, "last_used_at"));
    }
}
