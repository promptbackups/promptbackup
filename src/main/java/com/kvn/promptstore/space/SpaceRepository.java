package com.kvn.promptstore.space;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads the space things take. Text sizes come from the values' headers ({@code octet_length} doesn't read the text);
 * where a file is used is found by its address, as Largest first finds a conversation's files.
 */
@Repository
class SpaceRepository {

    /** A stored file as listed, before where it is used is looked up. */
    record StoredFile(String id, String filename, String contentType, long size, Instant createdAt) {
    }

    /** The places that show a file, the newest first, and how many there are in all. */
    record Places(List<SpaceUsed.Place> shown, long total) {
    }

    private final JdbcClient jdbc;

    SpaceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    SpaceUsed.Part chats() {
        return part("select count(*), coalesce(sum(octet_length(prompt)::bigint + octet_length(response)), 0)"
                + " from prompt_entry");
    }

    /** A note's title, its text and the copy of the question it was kept from. */
    SpaceUsed.Part notes() {
        return part("select count(*), coalesce(sum(octet_length(title)::bigint + octet_length(content)"
                + " + coalesce(octet_length(source_prompt), 0)), 0) from note");
    }

    SpaceUsed.Part files() {
        return part("select count(*), coalesce(sum(size_bytes), 0) from attachment");
    }

    SpaceUsed.Part recentlyDeleted() {
        return part("select count(*), coalesce(sum(octet_length(prompt)::bigint + octet_length(response)), 0)"
                + " from deleted_chat");
    }

    /** The {@code most} largest files, the biggest first (then the newest). */
    List<StoredFile> largest(int most) {
        return jdbc.sql("""
                select sha256, filename, content_type, size_bytes, created_at from attachment
                order by size_bytes desc, created_at desc, sha256
                limit ?""").param(most).query((rs, n) -> new StoredFile(rs.getString("sha256"),
                        rs.getString("filename"), rs.getString("content_type"), rs.getLong("size_bytes"),
                        instant(rs, "created_at"))).list();
    }

    /** A stored file's address in a text, in any case, its id captured: what the page shows as that file. */
    private static final String ADDRESS = "'/api/attachments/([0-9a-f]{64})', 'gi'";
    /** Only the texts holding an address are read for it (the trigram indexes find them on a large history). */
    private static final String MARK = "'%/api/attachments/%'";

    /**
     * For each of these files, the chats and notes that show it (its address in their text, in any case), the newest
     * first, at most {@code most}, and how many there are; a chat is called by its conversation's name, else its
     * question, a note by its title, each cut to {@code titleChars} characters as stored. All the files in one pass
     * over the chats and the notes.
     */
    Map<String, Places> places(List<String> ids, int most, int titleChars) {
        record Found(String id, SpaceUsed.Place place, long total) {
        }
        List<Found> found = jdbc.sql("""
                with chat_files as (
                    select distinct p.id, lower(m.found[1]) as sha256
                    from prompt_entry p
                    cross join lateral regexp_matches(p.prompt || ' ' || p.response, %1$s) as m(found)
                    where p.prompt ilike %2$s or p.response ilike %2$s
                ), note_files as (
                    select distinct n.id, lower(m.found[1]) as sha256
                    from note n
                    cross join lateral regexp_matches(n.content || ' ' || coalesce(n.source_prompt, ''), %1$s)
                        as m(found)
                    where n.content ilike %2$s or n.source_prompt ilike %2$s
                ), used as (
                    select cf.sha256, 'chat' as kind, p.id,
                           left(coalesce(p.conversation_title, p.prompt), :chars) as title, p.created_at as at
                    from chat_files cf join prompt_entry p on p.id = cf.id
                    where cf.sha256 = any(cast(:ids as text[]))
                    union all
                    select nf.sha256, 'note', n.id, left(n.title, :chars), n.updated_at
                    from note_files nf join note n on n.id = nf.id
                    where nf.sha256 = any(cast(:ids as text[]))
                ), ranked as (
                    select u.*, row_number() over (partition by u.sha256 order by u.at desc, u.id desc) as place,
                           count(*) over (partition by u.sha256) as total
                    from used u
                )
                select sha256, kind, id, title, total from ranked where place <= :most
                order by sha256, place""".formatted(ADDRESS, MARK))
                .param("ids", ids.toArray(String[]::new)).param("chars", titleChars + 1).param("most", most)
                .query((rs, n) -> new Found(rs.getString("sha256"), new SpaceUsed.Place(rs.getString("kind"),
                        rs.getLong("id"), rs.getString("title")), rs.getLong("total"))).list();
        Map<String, Places> places = new HashMap<>();
        for (String id : ids) {
            List<Found> of = found.stream().filter(f -> f.id().equals(id)).toList();
            places.put(id, new Places(of.stream().map(Found::place).toList(), of.isEmpty() ? 0 : of.getFirst().total()));
        }
        return places;
    }

    /** Which of these files a chat in Recently deleted shows (they are kept for it). */
    Set<String> inRecentlyDeleted(List<String> ids) {
        return new HashSet<>(jdbc.sql("""
                select distinct lower(m.found[1])
                from deleted_chat d
                cross join lateral regexp_matches(d.prompt || ' ' || d.response, %1$s) as m(found)
                where (d.prompt ilike %2$s or d.response ilike %2$s)
                  and lower(m.found[1]) = any(cast(:ids as text[]))""".formatted(ADDRESS, MARK))
                .param("ids", ids.toArray(String[]::new)).query(String.class).list());
    }

    private SpaceUsed.Part part(String sql) {
        return jdbc.sql(sql).query((rs, n) -> new SpaceUsed.Part(rs.getLong(1), rs.getLong(2))).single();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
