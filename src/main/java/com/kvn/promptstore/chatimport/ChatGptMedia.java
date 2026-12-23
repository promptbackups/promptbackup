package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.attachment.AttachmentService;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 *
 * <p>Pictures and sound hardly compress, so a small .zip that unpacks to far more is not a download: a file that
 * unpacks to more than {@value #RATIO} times its packed size (past {@value #RATIO_FLOOR} bytes) isn't kept, and one
 * import reads at most {@link Limits#bytes} of them (about twice the size of the file chosen) and
 * {@link Limits#files} files.
 */
final class ChatGptMedia {

    /**
     * How much one import keeps: at most {@code bytes} read from the download, from at most {@code files} files;
     * {@code packed}: the size of the download, which the packed sizes its files claim can't add up to more than;
     * {@code bySetting}: the bytes are the setting's ({@code promptstore.import.max-media-bytes}), which can be raised,
     * not about twice the download's size.
     */
    record Limits(long bytes, int files, long packed, boolean bySetting) {

        Limits(long bytes, int files) {
            this(bytes, files, Long.MAX_VALUE, true);
        }

        /** Room for a small .zip whose voice clips hold some silence (which packs well). */
        static final long SLACK = 16L << 20;

        /** Twice the size of the file chosen and {@link #SLACK} bytes more, at most {@code most}. */
        static Limits forUpload(long uploadBytes, long most, int files) {
            long twice = uploadBytes > (Long.MAX_VALUE - SLACK) / 2 ? Long.MAX_VALUE : 2 * uploadBytes + SLACK;
            return new Limits(Math.min(twice, most), files, uploadBytes, most <= twice);
        }
    }

    /** A file that unpacks to more than this many times its packed size is no picture or sound... */
    static final int RATIO = 20;
    /** ...once it is larger than this (a small one may well hold silence or a plain colour). */
    static final long RATIO_FLOOR = 1L << 20;

    /** The most characters of a text alternative: a long prompt is cut there. */
    static final int ALT_MOST = 500;
    private static final Logger log = LoggerFactory.getLogger(ChatGptMedia.class);
    /** What would break the Markdown of an image or isn't text: line breaks, tabs, controls, private-use marks. */
    private static final Pattern NOT_ONE_LINE = Pattern.compile("[\\s\\p{Cntrl}\\p{Co}]+");

    private enum Outcome { KEPT, MISSING, NOT_CHOSEN, TOO_LARGE, UNREADABLE, TOO_PACKED, OVER_LIMIT }

    /** {@code fresh}: kept now, not found kept already. */
    private record Result(Outcome outcome, String url, boolean fresh) {

        Result(Outcome outcome, String url) {
            this(outcome, url, false);
        }
    }

    private final ChatGptFiles files;
    private final AttachmentService attachments;
    private final Limits limits;
    private final Map<String, Result> results = new HashMap<>();
    private final Set<String> unknown = new HashSet<>();
    private long bytesRead;
    /** The packed sizes the files read claim, together: past {@link Limits#packed} they can't all be true. */
    private long packedClaimed;
    /** The files whose packed size is in {@link #packedClaimed}: each once, however many pointers find it. */
    private final Set<ZipEntry> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
    private int filesRead;
    private boolean saidBytes;
    private boolean saidFiles;
    int kept;
    int keptNew;
    int missing;
    /** Pictures in a part of the download that wasn't chosen, and voice clips in one. */
    int notChosen;
    int voiceClipsNotChosen;
    int voiceClips;
    int voiceClipsNew;
    int tooLarge;
    int unreadable;
    int tooPacked;
    int overLimit;

    ChatGptMedia(ChatGptFiles files, AttachmentService attachments, Limits limits) {
        this.files = files;
        this.attachments = attachments;
        this.limits = limits;
    }

    Limits limits() {
        return limits;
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
            if (m.id() == null) { // a pointer of a kind no download holds: missing, once however often it is shown
                missing += picture && (m.pointer() == null || unknown.add(m.pointer())) ? 1 : 0;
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
                        keptNew += result.fresh() ? 1 : 0;
                    } else {
                        voiceClips++;
                        voiceClipsNew += result.fresh() ? 1 : 0;
                    }
                }
                case MISSING -> missing += picture ? 1 : 0; // a voice clip often isn't in the download: no news
                case NOT_CHOSEN -> {
                    notChosen += picture ? 1 : 0;
                    voiceClipsNotChosen += picture ? 0 : 1;
                }
                case TOO_LARGE -> tooLarge++;
                case UNREADABLE -> unreadable++;
                case TOO_PACKED -> tooPacked++;
                case OVER_LIMIT -> overLimit++;
            }
        }
    }

    private Result keep(ChatGptExport.Media m, String chat, Consumer<String> note) {
        Optional<ZipEntry> found = files.find(m.id());
        if (found.isEmpty()) {
            return new Result(files.notChosen(m.id()) ? Outcome.NOT_CHOSEN : Outcome.MISSING, null);
        }
        ZipEntry entry = found.get();
        String what = m.kind() == ChatGptExport.Kind.PICTURE ? "a picture" : "a voice clip";
        if (entry.getSize() > attachments.maxBytes()) {
            note.accept(tooLarge(chat, what, entry.getSize()));
            return new Result(Outcome.TOO_LARGE, null);
        }
        if (filesRead >= limits.files()) {
            if (!saidFiles) {
                saidFiles = true;
                note.accept(String.format(Locale.ROOT, "Pictures and voice clips stopped at %,d files, the most one "
                        + "import keeps, so the rest weren't kept. This limit can be raised with the setting "
                        + "PROMPTSTORE_IMPORT_MAX_MEDIA_FILES.", limits.files()));
            }
            return new Result(Outcome.OVER_LIMIT, null);
        }
        // the 20 times rests on the packed size the .zip's list claims: those of the files read can't add up to more
        // than the whole download, and once they do, no claim from here on is believed
        if (claimed.add(entry)) {
            long size = Math.max(0, entry.getCompressedSize());
            packedClaimed = size > Long.MAX_VALUE - packedClaimed ? Long.MAX_VALUE : packedClaimed + size;
        }
        long packed = packedClaimed > limits.packed() ? 0 : packedLimit(entry);
        long left = limits.bytes() - bytesRead;
        if (entry.getSize() > packed) {
            note.accept(tooPacked(chat, what));
            return new Result(Outcome.TOO_PACKED, null);
        }
        if (left <= 0 || entry.getSize() > left) {
            return overBytes(note);
        }
        filesRead++;
        String filename = m.name() != null ? m.name() : m.kind() == ChatGptExport.Kind.PICTURE ? "picture" : "voice";
        Limited read = null;
        try (Limited in = new Limited(files.open(entry), Math.min(packed, left))) {
            read = in;
            Optional<AttachmentService.Stored> stored = attachments.keepFound(in, entry.getSize(), filename);
            return stored.map(s -> new Result(Outcome.KEPT, s.attachment().url(), s.created()))
                    .orElseGet(() -> new Result(Outcome.UNREADABLE, null));
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != HttpStatus.CONTENT_TOO_LARGE.value()) {
                throw e;
            }
            note.accept(tooLarge(chat, what, -1));
            return new Result(Outcome.TOO_LARGE, null);
        } catch (Limited.Exceeded e) {
            if (packed <= left) {
                note.accept(tooPacked(chat, what));
                return new Result(Outcome.TOO_PACKED, null);
            }
            return overBytes(note);
        } catch (IOException e) {
            log.warn("Could not read {} of the ChatGPT download: {}", ChatGptFiles.forLog(entry.getName()),
                    ChatGptFiles.forLog(e.getMessage()));
            return new Result(Outcome.UNREADABLE, null);
        } finally {
            bytesRead += read == null ? 0 : read.count;
        }
    }

    /** The most a file may unpack to: {@value #RATIO} times its packed size, or {@value #RATIO_FLOOR} bytes. */
    private static long packedLimit(ZipEntry entry) {
        long packed = entry.getCompressedSize();
        return packed < 0 || packed > Long.MAX_VALUE / RATIO ? Long.MAX_VALUE : Math.max(RATIO_FLOOR, packed * RATIO);
    }

    private Result overBytes(Consumer<String> note) {
        if (!saidBytes) {
            saidBytes = true;
            note.accept(stoppedAtBytes(limits));
        }
        return new Result(Outcome.OVER_LIMIT, null);
    }

    /** What an import says when it read as many bytes of pictures as it may: how to raise that when a setting can. */
    static String stoppedAtBytes(Limits limits) {
        String stopped = "Pictures and voice clips stopped at " + size(limits.bytes());
        return limits.bySetting()
                ? stopped + ", the most one import keeps, so the rest weren't kept. This limit can be raised with the "
                        + "setting PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES."
                : stopped + ", about twice the size of the file chosen and far more than pictures and sounds usually "
                        + "unpack to, so the rest weren't kept";
    }

    private static String tooPacked(String chat, String what) {
        return chat + ": " + what + " unpacks to far more than pictures and sounds usually do, so it wasn't kept";
    }

    /** A file's bytes up to {@code most}; reading past that throws {@link Exceeded}. Counts what was read. */
    private static final class Limited extends FilterInputStream {

        /** The file goes on past the limit. */
        static final class Exceeded extends IOException {
            private static final long serialVersionUID = 1L;

            Exceeded() {
                super("past the limit");
            }
        }

        private final long most;
        long count;

        Limited(InputStream in, long most) {
            super(in);
            this.most = most;
        }

        @Override
        public int read() throws IOException {
            if (count >= most) {
                return past();
            }
            int b = super.read();
            count += b >= 0 ? 1 : 0;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (count >= most) {
                return past();
            }
            int n = super.read(b, off, (int) Math.min(len, most - count));
            count += Math.max(n, 0);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            return 0;
        }

        /** At the limit: the end of the file, or one byte more, which is too many. */
        private int past() throws IOException {
            if (super.read() < 0) {
                return -1;
            }
            throw new Exceeded();
        }
    }

    private String tooLarge(String chat, String what, long size) {
        return chat + ": " + what + (size > 0 ? " of " + size(size) : "") + " is larger than the "
                + size(attachments.maxBytes()) + " limit for stored files, so it wasn't kept";
    }

    /** Where this picture or voice clip is served, or null when it wasn't kept. */
    String url(ChatGptExport.Media media) {
        Result result = media.id() == null ? null : results.get(media.id());
        return result == null ? null : result.url();
    }

    /** True for a picture or voice clip that is only in a part of the download not chosen. */
    boolean notChosen(ChatGptExport.Media media) {
        Result result = media.id() == null ? null : results.get(media.id());
        return result != null && result.outcome() == Outcome.NOT_CHOSEN;
    }

    /** The Markdown that shows this picture or voice clip where it was, or null when it wasn't kept. */
    String shown(ChatGptExport.Media media) {
        String url = url(media);
        return url == null ? null : markdown(media, url);
    }

    /** How a picture or voice clip kept at {@code url} is written in a chat. */
    static String markdown(ChatGptExport.Media media, String url) {
        return "![" + alt(media.alt()) + "](" + url + ")";
    }

    /**
     * A text alternative as an image's Markdown can hold it: on one line, square brackets as round ones, backticks as
     * apostrophes (both would end it or turn it into code), a backslash and a dollar sign as full-width ones (＼, ＄:
     * markdown.js would read an escape or a formula, "$E=mc^2$", there and drop it), at most {@value #ALT_MOST}
     * characters.
     */
    static String alt(String text) {
        String flat = NOT_ONE_LINE.matcher(text == null ? "" : text).replaceAll(" ").strip().replace('[', '(')
                .replace(']', ')').replace('`', '\'').replace('\\', '\uFF3C').replace('$', '\uFF04');
        if (flat.codePointCount(0, flat.length()) > ALT_MOST) {
            flat = flat.substring(0, flat.offsetByCodePoints(0, ALT_MOST - 1)).stripTrailing() + "\u2026";
        }
        return flat;
    }

    /** "16 GB", "1.5 GB", "100 MB", "640 KB" or "12 bytes", rounded up (app.js limitSize says them the same). */
    static String size(long bytes) {
        long kb = 1024;
        long mb = kb * kb;
        long gb = mb * kb;
        if (bytes >= gb) {
            long tenths = (long) Math.ceil(bytes / (double) gb * 10);
            return (tenths % 10 == 0 ? Long.toString(tenths / 10) : tenths / 10 + "." + tenths % 10) + " GB";
        }
        if (bytes >= mb) {
            return (bytes + mb - 1) / mb + " MB";
        }
        return bytes >= kb ? (bytes + kb - 1) / kb + " KB" : bytes + (bytes == 1 ? " byte" : " bytes");
    }
}
