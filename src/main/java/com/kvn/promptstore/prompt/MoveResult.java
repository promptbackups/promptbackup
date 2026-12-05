package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * What a move did, each list in the order the chats were asked for: {@code moved} are now in the workspace (with the
 * workspace each came from, so the move can be undone); {@code alreadyThere} were in it before; {@code duplicates}
 * stayed where they are because the workspace already holds the same question and answer; {@code missing} don't
 * exist (deleted, or never there).
 */
public record MoveResult(long workspaceId, String workspace, List<Moved> moved, List<Long> alreadyThere,
        List<Long> duplicates, List<Long> missing) {

    /** A chat now in the workspace, and the workspace it came from. */
    public record Moved(long id, long from) {
    }
}
