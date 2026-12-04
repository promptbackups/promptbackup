package com.kvn.promptstore.search;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits the search box text. Everything is passed to Postgres {@code websearch_to_tsquery} ("phrase", -exclude, OR)
 * except caret literals: {@code ^word} / {@code ^"some words"} must appear verbatim (case-insensitive), and
 * {@code -^word} must not appear. Literals exist for code tokens such as {@code @Transactional} that stemming mangles.
 */
public final class SearchQueryParser {

    private SearchQueryParser() {
    }

    public static ParsedQuery parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return ParsedQuery.EMPTY;
        }
        List<String> fts = new ArrayList<>();
        List<String> mustContain = new ArrayList<>();
        List<String> mustNotContain = new ArrayList<>();
        int n = raw.length();
        int i = 0;
        while (i < n) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            boolean negated = raw.startsWith("-^", i);
            if (negated || c == '^') {
                i += negated ? 2 : 1;
                String value;
                if (i < n && raw.charAt(i) == '"') {
                    int close = raw.indexOf('"', i + 1);
                    value = close < 0 ? raw.substring(i + 1) : raw.substring(i + 1, close);
                    i = close < 0 ? n : close + 1;
                } else {
                    int end = tokenEnd(raw, i);
                    value = raw.substring(i, end);
                    i = end;
                }
                if (!value.isBlank()) {
                    (negated ? mustNotContain : mustContain).add(value);
                }
                continue;
            }
            int start = i;
            boolean quoted = c == '"' || (c == '-' && i + 1 < n && raw.charAt(i + 1) == '"');
            if (quoted) {
                int open = c == '"' ? i : i + 1;
                int close = raw.indexOf('"', open + 1);
                i = close < 0 ? n : close + 1;
            } else {
                i = tokenEnd(raw, i);
            }
            fts.add(raw.substring(start, i));
        }
        return new ParsedQuery(String.join(" ", fts), List.copyOf(mustContain), List.copyOf(mustNotContain));
    }

    private static int tokenEnd(String raw, int from) {
        int end = from;
        while (end < raw.length() && !Character.isWhitespace(raw.charAt(end))) {
            end++;
        }
        return end;
    }
}
