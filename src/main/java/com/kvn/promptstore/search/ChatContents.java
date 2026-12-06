package com.kvn.promptstore.search;

/**
 * SQL for what a chat holds (see {@link ContentKind}), on {@code prompt_entry} rows under an alias. Media are found the
 * way markdown.js shows them: an image whose address is exactly {@code /api/attachments/<sha256>[/<name>]} (in angle
 * brackets or not, with or without a title, in the question or the answer, in any case) is a stored file shown inline:
 * a video or an audio clip when the name ends in a video or audio extension, else a picture. Text inside a code span or
 * block counts too (rare: a chat about that link syntax). Only fixed text is concatenated here, never user input.
 *
 * <p>Speed: the patterns have no capture groups (PostgreSQL then only finds where a match is, four times faster than
 * with groups), and the media conditions read only the chats the trigram indexes find holding the address.
 */
public final class ChatContents {

    /** The address of every stored file: a chat without it holds no media, and the text indexes find the ones with it. */
    static final String MEDIA_MARK = "/api/attachments/";

    private static final String NAME = "[a-z0-9_.-]";
    /** markdown.js VIDEO_NAME and AUDIO_NAME, without the dot. */
    private static final String VIDEO_EXT = "mp4|m4v|webm|mov|ogv|mkv";
    private static final String AUDIO_EXT = "mp3|m4a|aac|ogg|oga|wav|weba|flac|opus";

    /** One stored picture shown in the text: no name, or a name that doesn't end in a video or audio extension. */
    static final String IMAGE_PATTERN = image();
    /** One stored video shown in the text. */
    static final String VIDEO_PATTERN = shown("/" + NAME + "*\\.(?:" + VIDEO_EXT + ")", "/" + NAME + "*\\.(?:"
            + VIDEO_EXT + ")");
    /** One stored audio clip shown in the text. */
    static final String AUDIO_PATTERN = shown("/" + NAME + "*\\.(?:" + AUDIO_EXT + ")", "/" + NAME + "*\\.(?:"
            + AUDIO_EXT + ")");

    private ChatContents() {
    }

    /**
     * markdown.js IMAGE whose address is an ATTACHMENT_URL, for case-insensitive matching ({@code ~*}, flag 'i'):
     * "![words](address)" with the address in angle brackets or not, then an optional title. {@code angleName} and
     * {@code plainName} follow the 64 hex digits, inside and outside angle brackets.
     */
    private static String shown(String angleName, String plainName) {
        String address = "/api/attachments/[0-9a-f]{64}";
        return "!\\[(?:[^][\\n]|\\[[^][\\n]*\\])*\\]\\(\\s*(?:<[ \\t]*" + address + angleName + "[ \\t]*>|" + address
                + plainName + ")(?:\\s+(?:\"[^\"\\n]*\"|\\x27[^\\x27\\n]*\\x27))?\\s*\\)";
    }

    private static String image() {
        String media = "\\.(?:" + VIDEO_EXT + "|" + AUDIO_EXT + ")";
        // the name, unless the whole of it (up to what follows a name) ends in a video or audio extension
        return shown("(?:/(?!" + NAME + "*" + media + "[ \\t]*>)" + NAME + "+)?",
                "(?:/(?!" + NAME + "*" + media + "(?:\\s|\\)))" + NAME + "+)?");
    }

    /** The pattern of one kind of media. */
    static String pattern(ContentKind kind) {
        return switch (kind) {
            case IMAGE -> IMAGE_PATTERN;
            case VIDEO -> VIDEO_PATTERN;
            case AUDIO -> AUDIO_PATTERN;
            case CODE, HIGHLIGHT -> throw new IllegalArgumentException(kind + " is not a kind of media");
        };
    }

    /** True for a chat that may hold media; the trigram indexes on the prompt and the response answer it. */
    public static String mayHoldMedia(String alias) {
        return "(" + alias + ".prompt ilike '%" + MEDIA_MARK + "%' or " + alias + ".response ilike '%" + MEDIA_MARK
                + "%')";
    }

    /** True when the question or the answer of chat {@code alias} shows media of this kind (read in full: use behind {@link #mayHoldMedia}). */
    public static String shows(ContentKind kind, String alias) {
        String re = pattern(kind);
        return "(" + alias + ".prompt ~* '" + re + "' or " + alias + ".response ~* '" + re + "')";
    }

    /** How many stored files of this kind chat {@code alias} shows, in its question and its answer. */
    public static String count(ContentKind kind, String alias) {
        String re = pattern(kind);
        return "case when " + mayHoldMedia(alias) + " then (select count(*) from regexp_matches(" + alias + ".prompt, '"
                + re + "', 'gi')) + (select count(*) from regexp_matches(" + alias + ".response, '" + re
                + "', 'gi')) else 0 end";
    }

    /**
     * The condition "chat {@code alias} holds {@code kind}". For media, the chats holding it are worked out once, among
     * those the text indexes find, so that a list in date order never reads every chat's text to fill a page.
     */
    public static String condition(ContentKind kind, String alias) {
        return switch (kind) {
            case CODE -> "exists (select 1 from code_block cb where cb.prompt_id = " + alias + ".id)";
            case HIGHLIGHT -> "exists (select 1 from highlight hl where hl.prompt_id = " + alias + ".id)";
            case IMAGE, VIDEO, AUDIO -> alias + ".id in (select m.id from prompt_entry m where " + mayHoldMedia("m")
                    + " and " + shows(kind, "m") + ")";
        };
    }
}
