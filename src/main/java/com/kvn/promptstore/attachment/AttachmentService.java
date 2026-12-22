package com.kvn.promptstore.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;

/**
 * Stores image / video / audio files content-addressed (id = SHA-256 of the bytes, so the same file is kept once) and
 * deletes the ones no note or prompt mentions any more, after a grace period that covers an upload whose note is still
 * being saved.
 */
@Service
public class AttachmentService {

    static final Pattern ID = Pattern.compile("[0-9a-f]{64}");
    static final int MAX_SOURCE_URL = 2000;
    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    private final AttachmentRepository repository;
    private final DatabaseStatus database;
    private final long maxBytes;
    private final int graceHours;

    AttachmentService(AttachmentRepository repository, DatabaseStatus database,
            @Value("${promptstore.attachments.max-bytes:104857600}") long maxBytes,
            @Value("${promptstore.attachments.grace-hours:24}") int graceHours) {
        this.repository = repository;
        this.database = database;
        this.maxBytes = maxBytes;
        this.graceHours = Math.max(1, graceHours);
    }

    /** Result of {@link #store}: the attachment and whether these bytes were new. */
    public record Stored(Attachment attachment, boolean created) {
    }

    /**
     * Reads at most {@code maxBytes} from {@code body} and stores them; the type is the declared one when it is a
     * supported image/video/audio type, otherwise what the bytes look like (415 if they are none of those).
     */
    public Stored store(InputStream body, long declaredLength, String declaredType, String filename, String sourceUrl)
            throws IOException {
        if (declaredLength > maxBytes) {
            throw tooLarge(declaredLength);
        }
        byte[] data = body.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
        if (data.length > maxBytes) {
            throw tooLarge(-1);
        }
        if (data.length == 0) {
            throw new BadRequestException("The file is empty");
        }
        String type = MediaTypes.resolve(declaredType, data).orElseThrow(() -> new ResponseStatusException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only images, video and audio can be stored (got "
                        + (declaredType == null || declaredType.isBlank() ? "an unknown type" : declaredType) + ")"));
        Text.requireNoNul(sourceUrl, "sourceUrl");
        Text.requireNoNul(filename, "filename");
        String source = Text.meta(sourceUrl, MAX_SOURCE_URL);
        String id = sha256(data);
        boolean created = repository.insertIfAbsent(id, type, MediaTypes.filename(filename, source, type), source, data);
        return new Stored(repository.find(id).orElseThrow(), created);
    }

    /** The largest file stored, in bytes ({@code promptstore.attachments.max-bytes}). */
    public long maxBytes() {
        return maxBytes;
    }

    /**
     * Keeps a copy of a file found in a chat history download, like {@link #store}: its type is what its bytes look
     * like, else the first of {@code hints} (media types or file names, by their extension) that is an image, video or
     * audio type; empty when the file is none of those, or empty. Bytes already stored aren't sent to the database
     * again. A file over the limit is a 413 like {@link #store}, and nothing of it is stored.
     */
    public Optional<Stored> keepFound(InputStream body, String filename, String... hints) throws IOException {
        byte[] data = body.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
        if (data.length > maxBytes) {
            throw tooLarge(-1);
        }
        Optional<String> type = data.length == 0 ? Optional.empty() : MediaTypes.sniff(data);
        for (int i = 0; data.length > 0 && type.isEmpty() && i < hints.length; i++) {
            String hint = hints[i];
            type = MediaTypes.supported(hint).or(() -> MediaTypes.ofName(hint));
        }
        if (type.isEmpty()) {
            return Optional.empty();
        }
        String id = sha256(data);
        Optional<Attachment> stored = repository.find(id);
        if (stored.isPresent()) {
            return Optional.of(new Stored(stored.get(), false));
        }
        boolean created = repository.insertIfAbsent(id, type.get(), MediaTypes.filename(filename, null, type.get()),
                null, data);
        return Optional.of(new Stored(repository.find(id).orElseThrow(), created));
    }

    /**
     * Restores an attachment from an export, keeping its timestamp; true when it was new. The id must be the SHA-256 of
     * the bytes (notes reference it) and the bytes must be a supported image/video/audio type.
     */
    public boolean restore(String id, String contentType, String filename, String sourceUrl, Instant createdAt,
            byte[] data) {
        if (data == null || data.length == 0) {
            throw new BadRequestException("Attachment " + id + " in the export has no data");
        }
        String actual = sha256(data);
        if (!actual.equals(id)) {
            throw new BadRequestException("Attachment " + id + " in the export is damaged (its bytes hash to " + actual
                    + ")");
        }
        String type = MediaTypes.resolve(contentType, data).orElseThrow(() -> new BadRequestException(
                "Attachment " + id + " in the export is not an image, video or audio file"));
        String source = Text.meta(sourceUrl, MAX_SOURCE_URL);
        return repository.restore(id, type, MediaTypes.filename(filename, source, type), source, createdAt, data);
    }

    public Optional<Attachment.Content> load(String id) {
        String key = id == null ? "" : id.toLowerCase(Locale.ROOT);
        return ID.matcher(key).matches() ? repository.load(key) : Optional.empty();
    }

    /** Deletes attachments older than the grace period that no note or prompt mentions; returns how many. */
    public int deleteUnreferenced() {
        return repository.deleteUnreferenced(graceHours);
    }

    @Scheduled(cron = "${promptstore.attachments.cleanup-cron:0 15 3 * * *}")
    void nightlyCleanup() {
        if (!database.ready()) {
            return;
        }
        try {
            int deleted = deleteUnreferenced();
            if (deleted > 0) {
                log.info("Deleted {} attachment(s) that no note or prompt uses any more", deleted);
            }
        } catch (Exception e) {
            log.warn("Attachment clean-up failed: {}", e.getMessage());
        }
    }

    public static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private ResponseStatusException tooLarge(long size) {
        long mb = 1024 * 1024;
        return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The file is larger than the "
                + (maxBytes / mb) + " MB limit" + (size > 0 ? " (" + (size + mb - 1) / mb + " MB)" : "")
                + "; raise promptstore.attachments.max-bytes to store it");
    }
}
