package com.kvn.promptstore.highlight;

import java.time.Instant;
import java.util.List;

/** One page of every highlight, what still holds first, newest first, each with the chat it is in. */
public record HighlightPage(List<Item> items, long total, int page, int size) {

    /**
     * A highlight with its chat: the chat's workspace, its question (cut to a preview), when it was asked and by which
     * model and tool, and the name of its conversation (null without one). {@code kind}, {@code outdatedAt}: see
     * {@link Highlight}.
     */
    public record Item(long id, long promptId, String field, String quote, String note, String kind,
            Instant outdatedAt, Instant createdAt, Instant updatedAt, long workspaceId, String workspace,
            String promptPreview, Instant promptCreatedAt, String model, String source, String conversationTitle) {
    }
}
