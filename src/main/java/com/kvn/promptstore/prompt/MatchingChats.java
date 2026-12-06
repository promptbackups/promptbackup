package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * Every chat a search finds, not only one page: {@code total} of them, and the first ones (at most
 * {@value PromptService#MAX_MATCHING}) in the order of the list, so that the page can act on all of them at once.
 */
public record MatchingChats(long total, List<Item> items) {

    /** A chat the search found: where it is (a move says where they are now) and whether it is starred. */
    public record Item(long id, long workspaceId, boolean starred) {
    }
}
