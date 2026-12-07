package com.kvn.promptstore.search;

import java.util.Locale;
import com.kvn.promptstore.web.BadRequestException;

/**
 * AUTO = relevance when the query can be ranked, otherwise newest first; in the Starred list (only starred chats) the
 * user's own order. CUSTOM = the user's own order of the starred chats: they come first, the others newest first.
 */
public enum SortOrder {
    AUTO, RELEVANCE, NEWEST, OLDEST, CUSTOM;

    public static SortOrder from(String value) {
        if (value == null || value.isBlank()) {
            return AUTO;
        }
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(
                    "Unknown sort \"" + value + "\" (use auto, relevance, newest, oldest or custom)");
        }
    }
}
