package com.kvn.promptstore.suggestion;

import java.util.List;

/**
 * A change an AI tool suggests: {@code action} move (the chats {@code ids} to the workspace named {@code workspace},
 * made when applied if it is new), rename (the conversation of the one chat in {@code ids}, to {@code name}), delete
 * (the chats {@code ids}), mark (the words {@code quote} of the one chat in {@code ids} as a decision, an open question
 * or a dead end: {@code kind}, with an optional {@code note}) or outdated (the decisions, open questions and dead ends
 * {@code marks} no longer hold). {@code why} says why, in the tool's words; {@code source} is the tool, e.g.
 * claude-code-mcp.
 */
public record SuggestionRequest(String action, List<Long> ids, String workspace, String name, String why,
        String source, String kind, String quote, String note, List<Long> marks) {

    /** A suggestion for chats: a move, a rename or a delete. */
    public SuggestionRequest(String action, List<Long> ids, String workspace, String name, String why, String source) {
        this(action, ids, workspace, name, why, source, null, null, null, null);
    }
}
