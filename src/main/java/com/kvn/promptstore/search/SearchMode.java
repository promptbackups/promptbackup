package com.kvn.promptstore.search;

import java.util.Locale;
import com.kvn.promptstore.web.BadRequestException;

/** fulltext: stemmed websearch syntax + ^literals; fuzzy: typo tolerant (pg_trgm); exact: substring; regex: POSIX. */
public enum SearchMode {
    FULLTEXT, FUZZY, EXACT, REGEX;

    public static SearchMode from(String value) {
        if (value == null || value.isBlank()) {
            return FULLTEXT;
        }
        try {
            return valueOf(value.strip().replace("-", "").replace("_", "").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown search mode \"" + value + "\" (use fulltext, fuzzy, exact or regex)");
        }
    }
}
