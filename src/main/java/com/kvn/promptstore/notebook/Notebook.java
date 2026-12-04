package com.kvn.promptstore.notebook;

import java.time.Instant;

/** A named group of notes inside one workspace ("My Notes › General"). */
public record Notebook(long id, long workspaceId, String workspace, String name, long noteCount, Instant createdAt,
        Instant updatedAt) {
}
