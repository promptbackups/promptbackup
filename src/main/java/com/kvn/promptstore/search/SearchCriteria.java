package com.kvn.promptstore.search;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import com.kvn.promptstore.support.Text;

/**
 * Normalised search request (defaults applied, page size clamped to 1..200, tags normalised). {@code starred}: only
 * starred items (prompts; notes have no stars). {@code contains}: only chats that hold every one of these kinds of
 * content (prompts; never null). {@code source}: only chats saved by this AI tool, its id exactly as saved (prompts;
 * null: every tool). {@code aiTools}: a search an AI tool makes (MCP), which leaves out the workspaces the user hid
 * from AI tools.
 */
public record SearchCriteria(String q, SearchMode mode, SearchScope scope, SortOrder sort, Long workspaceId, String model,
        List<String> tags, Instant from, Instant to, int page, int size, boolean starred, Set<ContentKind> contains,
        String source, boolean aiTools) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 200;
    /** Longer search text is almost certainly a pasted document; a distinctive phrase finds the item. */
    public static final int MAX_QUERY = 2_000;

    public SearchCriteria {
        q = q == null ? "" : q;
        if (q.length() > MAX_QUERY) {
            throw new com.kvn.promptstore.web.BadRequestException("The search text is too long (" + q.length()
                    + " characters): use at most " + MAX_QUERY + ". A distinctive phrase is enough to find an item.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new com.kvn.promptstore.web.BadRequestException(
                    "The start date (from) is after the end date (to): swap them to search that period");
        }
        mode = mode == null ? SearchMode.FULLTEXT : mode;
        scope = scope == null ? SearchScope.ALL : scope;
        sort = sort == null ? SortOrder.AUTO : sort;
        model = model == null || model.isBlank() ? null : model.strip();
        source = source == null || source.isBlank() ? null : source.strip();
        tags = Text.normalizeTags(tags);
        page = Math.max(0, page);
        size = size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        contains = contains == null || contains.isEmpty() ? Set.of()
                : Collections.unmodifiableSet(EnumSet.copyOf(contains));
    }

    /** Criteria for every AI tool, as the app searches (nothing left out for AI tools). */
    public SearchCriteria(String q, SearchMode mode, SearchScope scope, SortOrder sort, Long workspaceId, String model,
            List<String> tags, Instant from, Instant to, int page, int size, boolean starred, Set<ContentKind> contains) {
        this(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, starred, contains, null, false);
    }

    /** Criteria without the contents filter. */
    public SearchCriteria(String q, SearchMode mode, SearchScope scope, SortOrder sort, Long workspaceId, String model,
            List<String> tags, Instant from, Instant to, int page, int size, boolean starred) {
        this(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, starred, Set.of(), null, false);
    }

    /** Criteria without the starred filter. */
    public SearchCriteria(String q, SearchMode mode, SearchScope scope, SortOrder sort, Long workspaceId, String model,
            List<String> tags, Instant from, Instant to, int page, int size) {
        this(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, false, Set.of(), null, false);
    }

    /** Builds criteria from raw request strings; invalid mode/scope/sort/dates raise a 400. */
    public static SearchCriteria fromRequest(String q, String mode, String scope, String sort, Long workspaceId,
            String model, List<String> tags, String from, String to, Integer page, Integer size, Boolean starred) {
        return new SearchCriteria(q, SearchMode.from(mode), SearchScope.from(scope), SortOrder.from(sort), workspaceId,
                model, tags, DateRange.parseFrom(from), DateRange.parseTo(to), page == null ? 0 : page,
                size == null ? DEFAULT_SIZE : size, Boolean.TRUE.equals(starred));
    }

    public long offset() {
        return (long) page * size;
    }

    /** The same search, keeping only the chats that hold every kind in {@code kinds}. */
    public SearchCriteria withContains(Set<ContentKind> kinds) {
        return new SearchCriteria(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, starred, kinds,
                source, aiTools);
    }

    /** The same search, keeping only the chats saved by the AI tool {@code tool} (blank: every tool). */
    public SearchCriteria withSource(String tool) {
        return new SearchCriteria(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, starred, contains,
                tool, aiTools);
    }

    /** The same search made by an AI tool: the workspaces the user hid from AI tools are left out. */
    public SearchCriteria forAiTools() {
        return new SearchCriteria(q, mode, scope, sort, workspaceId, model, tags, from, to, page, size, starred, contains,
                source, true);
    }
}
