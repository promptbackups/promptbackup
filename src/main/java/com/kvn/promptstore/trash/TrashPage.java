package com.kvn.promptstore.trash;

import java.time.Instant;
import java.util.List;

/**
 * One page of Recently deleted, last deleted first. {@code keepDays}: how long a deleted chat is kept; each item's
 * {@code keepUntil} is when it goes for good.
 */
public record TrashPage(List<Item> items, long total, int page, int size, int keepDays) {

    /**
     * A deleted chat: the start of its question and answer, where it was ({@code workspaceId} is null when that
     * workspace was deleted too; a restore makes it again by its name) and what comes back with it.
     */
    public record Item(long id, Long workspaceId, String workspace, String promptPreview, String responsePreview,
            String model, String source, Instant createdAt, boolean starred, int highlightCount, Instant deletedAt,
            Instant keepUntil) {
    }
}
