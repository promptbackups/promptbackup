package com.kvn.promptstore.attachment;

import java.time.Instant;

/**
 * A stored image, video or audio file. {@code id} is the SHA-256 of the bytes; notes embed {@code url}
 * ({@code /api/attachments/<id>/<filename>}) in their Markdown, e.g. {@code ![chart](/api/attachments/…/chart.png)}.
 */
public record Attachment(String id, String url, String contentType, String filename, long size, String sourceUrl,
        Instant createdAt) {

    public static final String URL_PREFIX = "/api/attachments/";

    static Attachment of(String id, String contentType, String filename, long size, String sourceUrl, Instant createdAt) {
        return new Attachment(id, URL_PREFIX + id + "/" + filename, contentType, filename, size, sourceUrl, createdAt);
    }

    /** The metadata plus the bytes, for serving the file. */
    public record Content(Attachment attachment, byte[] data) {
    }
}
