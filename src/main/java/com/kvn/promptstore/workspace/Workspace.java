package com.kvn.promptstore.workspace;

import java.time.Instant;

/**
 * A project/workspace that groups prompt entries, notebooks and notes. {@code path} is the project folder, if known;
 * {@code starredCount} how many of its prompt entries are starred; {@code codeCount} how many code blocks its answers
 * hold (the code library) and {@code highlightCount} how many passages of its chats are highlighted: both counted in the
 * list of workspaces only, null elsewhere. {@code archivedAt}: when it was taken out of the sidebar's list (archived),
 * null while it is in it.
 */
public record Workspace(long id, String name, String description, String path, Instant createdAt, long promptCount,
        long noteCount, long starredCount, Long codeCount, Long highlightCount, Instant archivedAt) {
}
