package com.kvn.promptstore.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small text helpers shared by prompts, notes and the MCP tools. */
public final class Text {

    public static final String ELLIPSIS = " …";
    private static final int MAX_TAGS = 50;
    private static final int MAX_TAG_LENGTH = 100;

    private Text() {
    }

    /**
     * First {@code max} code points plus " …" when cut; null-safe. Counts like SQL {@code left()}, which produced the
     * input, so text of exactly {@code max} emoji is not marked as cut.
     */
    public static String preview(String s, int max) {
        if (s == null) {
            return "";
        }
        if (s.length() <= max || s.codePointCount(0, s.length()) <= max) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, max)) + ELLIPSIS;
    }

    /** Rejects U+0000, which PostgreSQL text cannot store (the rest of the text stays verbatim — never stripped). */
    public static void requireNoNul(String value, String field) {
        if (value != null && value.indexOf('\u0000') >= 0) {
            throw new com.kvn.promptstore.web.BadRequestException(
                    field + " contains a NUL character (U+0000), which can't be stored. Remove it and try again.");
        }
    }

    /** First {@code max} UTF-16 units, one less when that would split a surrogate pair. */
    private static String cut(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
    }

    /** Hex SHA-256 over the parts joined with NUL separators. */
    public static String sha256(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    digest.update((byte) 0);
                }
                digest.update((parts[i] == null ? "" : parts[i]).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Trim, lowercase, drop blanks and duplicates (first occurrence wins), cap count and length. */
    public static List<String> normalizeTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            String clean = tag.strip().toLowerCase(Locale.ROOT);
            out.add(cut(clean, MAX_TAG_LENGTH));
            if (out.size() == MAX_TAGS) {
                break;
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * Cuts to at most {@code max} UTF-16 units, ending with "…" when cut, never splitting a surrogate pair.
     */
    public static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        int cut = max - 1;
        if (cut > 0 && Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut) + "…";
    }

    /** Metadata (model, source, ids, titles): blank → null, trimmed, truncated with "…". */
    public static String meta(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return truncate(value.strip(), maxLength);
    }

    public static final int DERIVED_TITLE_MAX = 120;
    public static final String UNTITLED = "Untitled note";
    private static final java.util.regex.Pattern LEADING_MARKERS =
            java.util.regex.Pattern.compile("^(?:\\s*(?:#{1,6}|>|[-+*]|\\d+[.)])\\s+)+");

    /**
     * Title for a note without one: the first non-empty line outside code fences of the source prompt, else of the
     * content (falling back to lines inside fences), without leading Markdown markers or *, _ and backticks.
     */
    public static String deriveTitle(String sourcePrompt, String content) {
        for (String text : new String[] {sourcePrompt, content}) {
            String line = firstLine(text);
            if (line != null) {
                return truncate(line, DERIVED_TITLE_MAX);
            }
        }
        return UNTITLED;
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String insideFence = null;
        boolean inFence = false;
        for (String raw : text.split("\\R")) {
            if (raw.strip().startsWith("```") || raw.strip().startsWith("~~~")) {
                inFence = !inFence;
                continue;
            }
            String clean = clean(raw);
            if (clean.isEmpty()) {
                continue;
            }
            if (!inFence) {
                return clean;
            }
            if (insideFence == null) {
                insideFence = clean;
            }
        }
        return insideFence;
    }

    private static String clean(String line) {
        String noMarkers = LEADING_MARKERS.matcher(line).replaceFirst("");
        return noMarkers.replace("*", "").replace("_", "").replace("`", "").strip().replaceAll("\\s{2,}", " ");
    }
}
