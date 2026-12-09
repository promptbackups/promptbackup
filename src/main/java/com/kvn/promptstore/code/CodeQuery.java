package com.kvn.promptstore.code;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kvn.promptstore.search.DateRange;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.web.BadRequestException;

/**
 * A search of the code library, checked. {@code terms}: words or "quoted phrases" that must all appear in the code,
 * ignoring case; nothing else is special ("-" and "%" are code). {@code language}: one name (see
 * {@link CodeBlocks#language}), null for any. {@code aiTools}: a search an AI tool makes (MCP), which leaves out the
 * workspaces the user hid from AI tools.
 */
public record CodeQuery(List<String> terms, String language, Long workspaceId, boolean starred, Instant from,
        Instant to, int page, int size, boolean aiTools) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    static final int MAX_TERMS = 10;

    private static final Pattern TERM = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    public static CodeQuery of(String q, String language, Long workspaceId, Boolean starred, String from, String to,
            Integer page, Integer size) {
        String text = q == null ? "" : q;
        if (text.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + text.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A distinctive line of the code is enough to find it.");
        }
        Instant start = DateRange.parseFrom(from);
        Instant end = DateRange.parseTo(to);
        if (start != null && end != null && start.isAfter(end)) {
            throw new BadRequestException(
                    "The start date (from) is after the end date (to): swap them to search that period");
        }
        int pageNumber = page == null ? 0 : Math.max(0, page);
        int pageSize = size == null || size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        return new CodeQuery(terms(text), language == null || language.isBlank() ? null : CodeBlocks.language(language),
                workspaceId, Boolean.TRUE.equals(starred), start, end, pageNumber, pageSize, false);
    }

    /** The same search made by an AI tool: the workspaces the user hid from AI tools are left out. */
    public CodeQuery forAiTools() {
        return new CodeQuery(terms, language, workspaceId, starred, from, to, page, size, true);
    }

    static List<String> terms(String q) {
        List<String> terms = new ArrayList<>();
        Matcher m = TERM.matcher(q);
        while (m.find() && terms.size() < MAX_TERMS) {
            String term = m.group(1) != null ? m.group(1) : m.group(2);
            if (!term.isBlank()) {
                terms.add(term);
            }
        }
        return terms;
    }

    long offset() {
        return (long) page * size;
    }
}
