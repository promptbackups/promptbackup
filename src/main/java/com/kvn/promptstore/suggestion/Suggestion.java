package com.kvn.promptstore.suggestion;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * A suggestion waiting for its user, as the Suggestions list shows it. {@code workspace} (move) is the workspace's
 * name, with {@code workspaceId} when it exists already; {@code title} (rename) is the new name and
 * {@code previousTitle} the conversation's name now, with how many {@code questions} it has. {@code count} chats are
 * still there and {@code missing} were deleted since; {@code chats} are the first {@value SuggestionService#CHATS_SHOWN}
 * of them, the newest first (for a rename or a mark: the chat it was given). A mark has its {@code kind}, the
 * {@code field} its words ({@code quote}, as the AI tool gave them) are in and its {@code note}. An outdated one lists
 * its {@code marks} still there (a decision, an open question or a dead end each): {@code count} of them still hold
 * and {@code missing} were removed since (or made plain highlights).
 */
public record Suggestion(long id, String action, String workspace, Long workspaceId, String title,
        String previousTitle, Integer questions, String reason, String source, OffsetDateTime createdAt, int count,
        int missing, List<Chat> chats, String kind, String field, String quote, String note, List<Mark> marks) {

    /** A chat of a suggestion: where it is now, the start of its question, its AI tool and day, and its star. */
    public record Chat(long id, long workspaceId, String workspace, String prompt, String source, String model,
            OffsetDateTime createdAt, boolean starred, String conversationTitle) {
    }

    /**
     * A mark an outdated suggestion says no longer holds: what it is, where and its words ({@code quoteCut} characters
     * left out), its note, when it was marked and when it stopped holding (null: it holds), and its chat: the start of
     * its question ({@code prompt}) and its workspace.
     */
    public record Mark(long id, long promptId, String kind, String field, String quote, int quoteCut, String note,
            OffsetDateTime markedAt, OffsetDateTime outdatedAt, String prompt, String workspace) {
    }
}
