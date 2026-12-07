package com.kvn.promptstore.suggestion;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * A suggestion waiting for its user, as the Suggestions list shows it. {@code workspace} (move) is the workspace's
 * name, with {@code workspaceId} when it exists already; {@code title} (rename) is the new name and
 * {@code previousTitle} the conversation's name now, with how many {@code questions} it has. {@code count} chats are
 * still there and {@code missing} were deleted since; {@code chats} are the first {@value SuggestionService#CHATS_SHOWN}
 * of them, the newest first (for a rename: the chat it was given).
 */
public record Suggestion(long id, String action, String workspace, Long workspaceId, String title,
        String previousTitle, Integer questions, String reason, String source, OffsetDateTime createdAt, int count,
        int missing, List<Chat> chats) {

    /** A chat of a suggestion: where it is now, the start of its question, its AI tool and day, and its star. */
    public record Chat(long id, long workspaceId, String workspace, String prompt, String source, String model,
            OffsetDateTime createdAt, boolean starred, String conversationTitle) {
    }
}
