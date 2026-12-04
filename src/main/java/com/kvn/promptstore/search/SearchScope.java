package com.kvn.promptstore.search;

import java.util.Locale;
import com.kvn.promptstore.web.BadRequestException;

/** Which text is searched: prompt + response (ALL), prompt only, or response only. Notes ignore the scope. */
public enum SearchScope {
    ALL, PROMPT, RESPONSE;

    public static SearchScope from(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("both")) {
            return ALL;
        }
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown scope \"" + value + "\" (use all, prompt or response)");
        }
    }
}
