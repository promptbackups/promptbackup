package com.kvn.promptstore.highlight;

/** A new highlight: see {@link Highlight}. Only {@code note} and {@code kind} may be left out. */
public record HighlightRequest(String field, String quote, String prefix, String suffix, Integer position,
        String note, String kind) {
}
