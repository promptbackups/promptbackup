package com.kvn.promptstore.search;

import java.util.List;

/**
 * A full-text query split into the part handed to {@code websearch_to_tsquery} and verbatim literals
 * ({@code ^literal} must appear, {@code -^literal} must not appear).
 */
public record ParsedQuery(String ftsText, List<String> mustContain, List<String> mustNotContain) {

    public static final ParsedQuery EMPTY = new ParsedQuery("", List.of(), List.of());

    public boolean isEmpty() {
        return ftsText.isBlank() && mustContain.isEmpty() && mustNotContain.isEmpty();
    }
}
