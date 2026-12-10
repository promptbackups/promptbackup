package com.kvn.promptstore.note;

import java.time.Instant;
import java.util.List;

/**
 * A curated note in a workspace notebook ("My Notes"), optionally promoted from a backed-up prompt; {@code aiPinnedAt}:
 * since when it is pinned for AI tools (null: not pinned).
 */
public record Note(long id, long workspaceId, String workspace, long notebookId, String notebook, String title,
        String content, List<String> tags, String source, String model, Long sourcePromptId, String sourcePrompt,
        Instant createdAt, Instant updatedAt, Instant aiPinnedAt) {
}
