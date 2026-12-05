package com.kvn.promptstore.search;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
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

    private Snippets() {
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
