package com.kvn.promptstore.notebook;

import java.time.Instant;

/**
 * A named group of notes inside one workspace ("My Notes › General"). {@code noteOrder}: how it lists its notes,
 * edited (the usual: the last edited first), newest, oldest or title ({@link NoteOrder}).
 */
public record Notebook(long id, long workspaceId, String workspace, String name, long noteCount, Instant createdAt,
        Instant updatedAt, String noteOrder) {
}
