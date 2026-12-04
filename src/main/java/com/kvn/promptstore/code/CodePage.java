package com.kvn.promptstore.code;

import java.util.List;

/**
 * One page of the code library, newest answers first. {@code languages}: how many blocks of each language match
 * everything but the language filter, most first. {@code pending}: answers not yet read for code (saved before the
 * library existed or restored from a backup); the background job reads them within minutes.
 */
public record CodePage(List<CodeSnippet> items, long total, int page, int size, long tookMs,
        List<LanguageCount> languages, long pending) {

    public record LanguageCount(String language, long count) {
    }
}
