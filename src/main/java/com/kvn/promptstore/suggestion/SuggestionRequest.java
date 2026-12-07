package com.kvn.promptstore.suggestion;

import java.util.List;

/**
 * A change an AI tool suggests: {@code action} move (the chats {@code ids} to the workspace named {@code workspace},
 * made when applied if it is new), rename (the conversation of the one chat in {@code ids}, to {@code name}) or delete
 * (the chats {@code ids}). {@code why} says why, in the tool's words; {@code source} is the tool, e.g. claude-code-mcp.
 */
public record SuggestionRequest(String action, List<Long> ids, String workspace, String name, String why,
        String source) {
}
