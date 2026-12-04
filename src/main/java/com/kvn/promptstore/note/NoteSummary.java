package com.kvn.promptstore.note;

import java.time.Instant;
import java.util.List;

/** Note search-result row with a content preview (≤600 chars); {@code score} is null when sorted by date. */
public record NoteSummary(long id, long workspaceId, String workspace, long notebookId, String notebook, String title,
        String contentPreview, int contentLength, List<String> tags, String source, Long sourcePromptId,
        Instant createdAt, Instant updatedAt, Double score) {
}
