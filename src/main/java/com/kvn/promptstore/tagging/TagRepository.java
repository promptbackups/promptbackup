package com.kvn.promptstore.tagging;

import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Tags across chats (prompt_entry) and notes; the GIN indexes on their tags find the rows of one tag. */
@Repository
class TagRepository {

    private static final Set<String> TABLES = Set.of("prompt_entry", "note");

    private final JdbcClient jdbc;

    TagRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<TagManager.TagUse> uses() {
        return jdbc.sql("""
                select tag, sum(chats) as chats, sum(notes) as notes from (
                    select t.tag, count(*) as chats, 0 as notes from prompt_entry p, unnest(p.tags) as t(tag)
                    group by t.tag
                    union all
                    select t.tag, 0, count(*) from note n, unnest(n.tags) as t(tag) group by t.tag) u
                group by tag order by sum(chats) + sum(notes) desc, tag""")
                .query((rs, row) -> new TagManager.TagUse(rs.getString("tag"), rs.getLong("chats"),
                        rs.getLong("notes")))
                .list();
    }

    boolean inUse(String tag) {
        return jdbc.sql("""
                select exists(select 1 from prompt_entry where tags @> array[?]::text[])
                    or exists(select 1 from note where tags @> array[?]::text[])""")
                .params(tag, tag).query(Boolean.class).single();
    }

    /** {@code from} becomes {@code to} in its place, or goes where {@code to} is there already; then chosen by hand. */
    int rename(String table, String from, String to) {
        return jdbc.sql("""
                update %s set tags = case when ? = any(tags) then array_remove(tags, ?)
                                          else array_replace(tags, ?, ?) end,
                    auto_tags = '{}', tagged_version = ?
                where tags @> array[?]::text[]""".formatted(checked(table)))
                .params(to, from, from, to, Tagging.CHOSEN, from).update();
    }

    /** Takes {@code tag} off; the rest of the tags are chosen by hand from then on. */
    int delete(String table, String tag) {
        return jdbc.sql("""
                update %s set tags = array_remove(tags, ?), auto_tags = '{}', tagged_version = ?
                where tags @> array[?]::text[]""".formatted(checked(table)))
                .params(tag, Tagging.CHOSEN, tag).update();
    }

    private static String checked(String table) {
        if (!TABLES.contains(table)) {
            throw new IllegalArgumentException(table);
        }
        return table;
    }
}
