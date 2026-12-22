package com.kvn.promptstore.attachment;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.support.SqlBinaryValue;
import org.springframework.stereotype.Repository;

@Repository
class AttachmentRepository {

    private static final String META = "sha256, content_type, filename, size_bytes, source_url, created_at";

    private final JdbcClient jdbc;

    AttachmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts unless a file with these bytes is already stored; true when it was new. The bytes are streamed to the
     * database, not copied first (the driver copies an array it is given: a 100 MB file would be held twice).
     */
    boolean insertIfAbsent(String sha256, String contentType, String filename, String sourceUrl, byte[] data) {
        return jdbc.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, source_url, data)
                values (?, ?, ?, ?, ?, ?)
                on conflict (sha256) do nothing""")
                .params(sha256, contentType, filename, (long) data.length, sourceUrl, streamed(data)).update() == 1;
    }

    private static SqlTypeValue streamed(byte[] data) {
        return (ps, index, sqlType, typeName) -> ps.setBinaryStream(index, new ByteArrayInputStream(data),
                data.length);
    }

    /** Like {@link #insertIfAbsent} but keeps the exported creation time. */
    boolean restore(String sha256, String contentType, String filename, String sourceUrl, Instant createdAt,
            byte[] data) {
        return jdbc.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, source_url, data, created_at)
                values (?, ?, ?, ?, ?, ?, coalesce(cast(? as timestamptz), now()))
                on conflict (sha256) do nothing""")
                .params(sha256, contentType, filename, (long) data.length, sourceUrl, data,
                        createdAt == null ? null : createdAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /**
     * Like {@link #restore(String, String, String, String, Instant, byte[])}, the {@code size} bytes read from
     * {@code data} as they are sent to the database, never whole in memory.
     */
    boolean restore(String sha256, String contentType, String filename, String sourceUrl, Instant createdAt,
            InputStream data, long size) {
        return jdbc.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, source_url, data, created_at)
                values (?, ?, ?, ?, ?, ?, coalesce(cast(? as timestamptz), now()))
                on conflict (sha256) do nothing""")
                .params(sha256, contentType, filename, size, sourceUrl, new SqlBinaryValue(data, size),
                        createdAt == null ? null : createdAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /** Whether a file with these bytes (this SHA-256) is stored. */
    boolean exists(String sha256) {
        return jdbc.sql("select exists (select 1 from attachment where sha256 = ?)").param(sha256)
                .query(Boolean.class).single();
    }

    Optional<Attachment> find(String sha256) {
        return jdbc.sql("select " + META + " from attachment where sha256 = ?").param(sha256)
                .query(AttachmentRepository::map).optional();
    }

    /** {@code length} bytes of the file from {@code offset} (0-based); null when it is no longer stored. */
    byte[] chunk(String sha256, long offset, int length) {
        // a bytea holds at most 1 GB: its offsets are integers
        return jdbc.sql("select substring(data from ? for ?) from attachment where sha256 = ?")
                .params(Math.toIntExact(offset + 1), length, sha256).query(byte[].class).optional().orElse(null);
    }

    Optional<Attachment.Content> load(String sha256) {
        return jdbc.sql("select " + META + ", data from attachment where sha256 = ?").param(sha256)
                .query((rs, n) -> new Attachment.Content(map(rs, n), rs.getBytes("data"))).optional();
    }

    /** Deletes files older than the grace period that no note or prompt text mentions; returns how many. */
    int deleteUnreferenced(int graceHours) {
        return jdbc.sql("""
                delete from attachment a
                where a.created_at < now() - make_interval(hours => ?)
                  and not exists (select 1 from note n
                                  where n.content like '%' || a.sha256 || '%'
                                     or n.source_prompt like '%' || a.sha256 || '%')
                  and not exists (select 1 from prompt_entry p
                                  where p.response like '%' || a.sha256 || '%'
                                     or p.prompt like '%' || a.sha256 || '%')
                  and not exists (select 1 from deleted_chat d
                                  where d.response like '%' || a.sha256 || '%'
                                     or d.prompt like '%' || a.sha256 || '%')""")
                .param(graceHours).update();
    }

    private static Attachment map(ResultSet rs, int row) throws SQLException {
        Instant created = rs.getObject("created_at", OffsetDateTime.class).toInstant();
        return Attachment.of(rs.getString("sha256"), rs.getString("content_type"), rs.getString("filename"),
                rs.getLong("size_bytes"), rs.getString("source_url"), created);
    }
}
