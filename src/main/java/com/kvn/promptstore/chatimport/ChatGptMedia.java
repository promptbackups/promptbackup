package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.attachment.AttachmentService;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Keeps the pictures and voice clips of one ChatGPT download as stored files ({@link AttachmentService}: by the
 * SHA-256 of their bytes, so a picture in two chats is kept once), each read from the .zip once, and counts how that
 * went. One kept is shown the way the Chrome extension's images are: {@code ![text alternative](/api/attachments/…)}
 * in the chat's text. A file is read only up to the size limit, one at a time, never the whole download.
 */
final class ChatGptMedia {

    /** The most characters of a text alternative: a long prompt is cut there. */
    static final int ALT_MOST = 500;
    private static final Logger log = LoggerFactory.getLogger(ChatGptMedia.class);
    /** What would break the Markdown of an image or isn't text: line breaks, tabs, controls, private-use marks. */
    private static final Pattern NOT_ONE_LINE = Pattern.compile("[\\s\\p{Cntrl}\\p{Co}]+");

    private enum Outcome { KEPT, MISSING, TOO_LARGE, UNREADABLE }

    private record Result(Outcome outcome, String url) {
    }

    private final ChatGptFiles files;
    private final AttachmentService attachments;
    private final Map<String, Result> results = new HashMap<>();
    int kept;
    int missing;
    int voiceClips;
    int tooLarge;
    int unreadable;

    ChatGptMedia(ChatGptFiles files, AttachmentService attachments) {
        this.files = files;
        this.attachments = attachments;
    }

    /** Whether these are the files of this download. */
    boolean of(ChatGptFiles files) {
        return this.files == files;
    }

    /**
     * Keeps the pictures and voice clips of one exchange that this download hasn't kept yet; {@code note} hears why
     * one of {@code chat} (as problems name a chat) couldn't be kept.
     */
    void keep(List<ChatGptExport.Media> media, String chat, Consumer<String> note) {
        for (ChatGptExport.Media m : media) {
            boolean picture = m.kind() == ChatGptExport.Kind.PICTURE;
            if (m.id() == null) {
                missing += picture ? 1 : 0; // a pointer of a kind no download holds
                continue;
            }
            if (results.containsKey(m.id())) {
                continue;
            }
            Result result = keep(m, chat, note);
            results.put(m.id(), result);
            switch (result.outcome()) {
                case KEPT -> {
                    if (picture) {
                        kept++;
                    } else {
                        voiceClips++;
                    }
                }
                case MISSING -> missing += picture ? 1 : 0; // a voice clip often isn't in the download: no news
                case TOO_LARGE -> tooLarge++;
                case UNREADABLE -> unreadable++;
            }
        }
    }

    private Result keep(ChatGptExport.Media m, String chat, Consumer<String> note) {
        Optional<ZipEntry> found = files.find(m.id());
        if (found.isEmpty()) {
            return new Result(Outcome.MISSING, null);
        }
        ZipEntry entry = found.get();
        String what = m.kind() == ChatGptExport.Kind.PICTURE ? "a picture" : "a voice clip";
        if (entry.getSize() > attachments.maxBytes()) {
            note.accept(tooLarge(chat, what, entry.getSize()));
            return new Result(Outcome.TOO_LARGE, null);
        }
        String filename = m.name() != null ? m.name() : m.kind() == ChatGptExport.Kind.PICTURE ? "picture" : "voice";
        try (InputStream in = files.open(entry)) {
            Optional<AttachmentService.Stored> stored = attachments.keepFound(in, filename, m.type(),
                    files.indexName(m.id()), m.name(), entry.getName());
            return stored.map(s -> new Result(Outcome.KEPT, s.attachment().url()))
                    .orElseGet(() -> new Result(Outcome.UNREADABLE, null));
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != HttpStatus.CONTENT_TOO_LARGE.value()) {
                throw e;
            }
            note.accept(tooLarge(chat, what, -1));
            return new Result(Outcome.TOO_LARGE, null);
        } catch (IOException e) {
            log.warn("Could not read {} of the ChatGPT download: {}", entry.getName(), e.getMessage());
            return new Result(Outcome.UNREADABLE, null);
        }
    }

    private String tooLarge(String chat, String what, long size) {
        return chat + ": " + what + (size > 0 ? " of " + size(size) : "") + " is larger than the "
                + size(attachments.maxBytes()) + " limit for stored files, so it wasn't kept";
    }

    /** The Markdown that shows this picture or voice clip where it was, or null when it wasn't kept. */
    String shown(ChatGptExport.Media media) {
        Result result = media.id() == null ? null : results.get(media.id());
        return result == null || result.url() == null ? null : "![" + alt(media.alt()) + "](" + result.url() + ")";
    }

    /**
     * A text alternative as an image's Markdown can hold it: on one line, square brackets as round ones, backticks as
     * apostrophes (both would end it or turn it into code), a backslash as a full-width one and "$$" as "$ $"
     * (markdown.js would read an escape or a formula there and drop it), at most {@value #ALT_MOST} characters.
     */
    static String alt(String text) {
        String flat = NOT_ONE_LINE.matcher(text == null ? "" : text).replaceAll(" ").strip().replace('[', '(')
                .replace(']', ')').replace('`', '\'').replace('\\', '\uFF3C');
        while (flat.contains("$$")) {
            flat = flat.replace("$$", "$ $");
        }
        if (flat.codePointCount(0, flat.length()) > ALT_MOST) {
            flat = flat.substring(0, flat.offsetByCodePoints(0, ALT_MOST - 1)).stripTrailing() + "\u2026";
        }
        return flat;
    }

    /** "100 MB", "640 KB" or "12 bytes". */
    static String size(long bytes) {
        long kb = 1024;
        long mb = kb * kb;
        if (bytes >= mb) {
            return (bytes + mb - 1) / mb + " MB";
        }
        return bytes >= kb ? (bytes + kb - 1) / kb + " KB" : bytes + (bytes == 1 ? " byte" : " bytes");
    }
}
