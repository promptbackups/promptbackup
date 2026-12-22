package com.kvn.promptstore.search;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain-text snippets with {@code [[HL]]…[[/HL]]} markers for non-full-text modes: a window of {@code width} chars
 * around the first non-empty match (scan capped at {@value #SCAN_CAP} chars), ellipses where cut, every in-window
 * match marked. Zero-width matches are skipped, so patterns like {@code x*} cannot loop. Surrogate pairs stay whole.
 */
public final class Snippets {

    public static final int SCAN_CAP = 50_000;
    public static final String HL = "[[HL]]";
    public static final String END = "[[/HL]]";
    public static final int PROMPT_WIDTH = 220;
    public static final int RESPONSE_WIDTH = 420;
    private static final String ELLIPSIS = "…";
    private static final int MAX_MATCHES = 1_000;

    // A stored picture, video or sound in Markdown, as app.js PROMPT_MEDIA reads it: its words (one level of [ ] in
    // them), then its address. Written once for Java, where every run that a following part could also match is
    // possessive ("*+", "++", "?+") so a match attempt costs time in proportion to the text, not its square (49,000
    // spaces after an address took 23 s): nothing a run gives up could let the rest match, as the parts after each
    // run can't start with what it holds. PostgreSQL (ARE) has no possessive forms and needs none: sql() drops the
    // marks, so snippets cut by ts_headline and in Java read the same pictures.
    private static final String WORDS = "!\\[([^\\[\\]\\n]*+(?:\\[[^\\[\\]\\n]*+\\][^\\[\\]\\n]*+){0,100})\\]";
    private static final String BLANK = "!\\[\\s*+\\]";
    private static final String TITLE = "(?:\\s++(?:\"[^\"\\n]*+\"|'[^'\\n]*+'))?\\s*+\\)";
    private static final String AT = "\\(\\s*+(?:<[ \\t]*+)?/api/attachments/[0-9a-fA-F]{64}";
    private static final String CLOSE = "(?:[ \\t]*+>)?" + TITLE;
    private static final String ADDRESS = AT + "(/[\\w.-]+)?" + CLOSE;
    private static final String VIDEO = "mp4|m4v|webm|mov|ogv|mkv";
    private static final String AUDIO = "mp3|m4a|aac|ogg|oga|wav|weba|flac|opus";
    private static final Pattern MEDIA = Pattern.compile(WORDS + ADDRESS, Pattern.CASE_INSENSITIVE);
    private static final Pattern VIDEO_NAME = Pattern.compile(".*\\.(?:" + VIDEO + ")", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUDIO_NAME = Pattern.compile(".*\\.(?:" + AUDIO + ")", Pattern.CASE_INSENSITIVE);

    private Snippets() {
    }

    /**
     * The text with each stored picture, video or sound ({@code ![words](/api/attachments/<id>/<name>)}) as its words
     * in brackets, or what it is when it has none ({@code [image]}, {@code [video]}, {@code [audio clip]}, as the
     * page names them): a snippet then shows what the picture is, not a long address it may be cut in the middle of.
     * Only for showing: the stored text is never changed.
     */
    public static String pictureWords(String text) {
        return pictureWords(text, System.nanoTime() + DEFAULT_BUDGET_NANOS);
    }

    /**
     * Like {@link #pictureWords(String)}, giving up at {@code deadlineNanos} ({@link System#nanoTime()} clock), the
     * deadline the snippets of a page share: the text is then left as it is.
     */
    public static String pictureWords(String text, long deadlineNanos) {
        if (text == null || !text.contains("![")) {
            return text;
        }
        try {
            return MEDIA.matcher(new Deadlined(text, deadlineNanos)).replaceAll(m -> Matcher.quoteReplacement("["
                    + (m.group(1).isBlank() ? kind(m.group(2)) : m.group(1)) + "]"));
        } catch (Timeout e) {
            return text;
        }
    }

    private static String kind(String name) {
        if (name != null && VIDEO_NAME.matcher(name).matches()) {
            return "video";
        }
        return name != null && AUDIO_NAME.matcher(name).matches() ? "audio clip" : "image";
    }

    /**
     * {@link #pictureWords} in SQL, for a text {@code expression} cut by the database (ts_headline); needs
     * {@link #pictureWordsParams()} among the query's named parameters.
     */
    public static String pictureWordsSql(String expression) {
        String words = expression;
        words = "regexp_replace(" + words + ", :pbBlankVideo, '[video]', 'gi')";
        words = "regexp_replace(" + words + ", :pbBlankAudio, '[audio clip]', 'gi')";
        words = "regexp_replace(" + words + ", :pbBlank, '[image]', 'gi')";
        words = "regexp_replace(" + words + ", :pbMedia, '[\\1]', 'gi')";
        return "(case when strpos(" + expression + ", '![') > 0 then " + words + " else " + expression + " end)";
    }

    /** The named parameters {@link #pictureWordsSql} uses. */
    public static Map<String, Object> pictureWordsParams() {
        String blank = BLANK + AT + "/[\\w.-]*\\.(?:%s)" + CLOSE;
        return Map.of("pbBlankVideo", sql(blank.formatted(VIDEO)), "pbBlankAudio", sql(blank.formatted(AUDIO)),
                "pbBlank", sql(BLANK + ADDRESS), "pbMedia", sql(WORDS + ADDRESS));
    }

    /** A pattern above as PostgreSQL reads it: without the possessive marks, which it lacks (and has no need of). */
    static String sql(String pattern) {
        return pattern.replace("*+", "*").replace("++", "+").replace("?+", "?");
    }

    /** Case-insensitive literal pattern, or null for blank text. */
    public static Pattern literal(String text) {
        return text == null || text.isBlank() ? null
                : Pattern.compile(Pattern.quote(text.strip()), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** Case-insensitive alternation of the whitespace-separated tokens longer than one character, or null. */
    public static Pattern tokens(String text) {
        if (text == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String token : text.strip().split("\\s+")) {
            if (token.length() > 1) {
                parts.add(Pattern.quote(token));
            }
        }
        return parts.isEmpty() ? null
                : Pattern.compile(String.join("|", parts), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** Default time budget for one snippet when the caller gives no shared deadline. */
    public static final long DEFAULT_BUDGET_NANOS = 100_000_000L;

    public static String window(String text, Pattern pattern, int width) {
        return window(text, pattern, width, System.nanoTime() + DEFAULT_BUDGET_NANOS);
    }

    /**
     * Like {@link #window(String, Pattern, int)} but gives up matching at {@code deadlineNanos} ({@link System#nanoTime()}
     * clock): user regexes can backtrack catastrophically, so a timed-out snippet falls back to the plain head.
     */
    public static String window(String text, Pattern pattern, int width, long deadlineNanos) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        try {
            return windowWithin(text, pattern, width, deadlineNanos);
        } catch (Timeout e) {
            return windowWithin(text, null, width, Long.MAX_VALUE); // plain head, no highlights
        }
    }

    private static String windowWithin(String text, Pattern pattern, int width, long deadlineNanos) {
        String scan = text.length() > SCAN_CAP ? text.substring(0, safeEnd(text, SCAN_CAP)) : text;
        int first = -1;
        int firstEnd = -1;
        if (pattern != null) {
            Matcher m = pattern.matcher(new Deadlined(scan, deadlineNanos));
            int guard = 0;
            while (guard++ < MAX_MATCHES && m.find()) {
                if (m.end() > m.start()) {
                    first = m.start();
                    firstEnd = m.end();
                    break;
                }
            }
        }
        int start;
        int end;
        if (first < 0) {
            start = 0;
            end = Math.min(width, scan.length());
        } else {
            int pad = Math.max(0, (width - (firstEnd - first)) / 2);
            start = Math.max(0, first - pad);
            end = Math.min(scan.length(), start + width);
            start = Math.max(0, end - width);
        }
        start = safeStart(scan, start);
        end = safeEnd(scan, end);
        String slice = scan.substring(start, end);

        StringBuilder out = new StringBuilder(slice.length() + 32);
        if (start > 0) {
            out.append(ELLIPSIS);
        }
        if (pattern == null) {
            out.append(slice);
        } else {
            Matcher m = pattern.matcher(new Deadlined(slice, deadlineNanos));
            int last = 0;
            int guard = 0;
            while (guard++ < MAX_MATCHES && m.find()) {
                if (m.end() == m.start()) {
                    continue;
                }
                out.append(slice, last, m.start()).append(HL).append(m.group()).append(END);
                last = m.end();
            }
            out.append(slice, last, slice.length());
        }
        if (start + slice.length() < text.length()) {
            out.append(ELLIPSIS);
        }
        return out.toString();
    }

    /** Thrown when snippet matching runs past its deadline. */
    private static final class Timeout extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        Timeout() {
            super(null, null, false, false);
        }
    }

    /** CharSequence that aborts regex matching (which reads through charAt) once the deadline has passed. */
    private static final class Deadlined implements CharSequence {
        private final CharSequence inner;
        private final long deadlineNanos;
        private int reads;

        Deadlined(CharSequence inner, long deadlineNanos) {
            this.inner = inner;
            this.deadlineNanos = deadlineNanos;
        }

        @Override
        public char charAt(int index) {
            if ((++reads & 0x3FF) == 0 && System.nanoTime() > deadlineNanos) {
                throw new Timeout();
            }
            return inner.charAt(index);
        }

        @Override
        public int length() {
            return inner.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new Deadlined(inner.subSequence(start, end), deadlineNanos);
        }

        @Override
        public String toString() {
            return inner.toString();
        }
    }

    /** Moves a cut point left so it never separates a surrogate pair. */
    private static int safeEnd(String s, int end) {
        return end > 0 && end < s.length() && Character.isHighSurrogate(s.charAt(end - 1)) ? end - 1 : end;
    }

    private static int safeStart(String s, int start) {
        return start > 0 && start < s.length() && Character.isLowSurrogate(s.charAt(start)) ? start + 1 : start;
    }
}
