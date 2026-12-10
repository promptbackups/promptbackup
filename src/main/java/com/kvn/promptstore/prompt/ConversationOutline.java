package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * A conversation's outline, for reading it on one page: its questions (of a session, or a chat alone, likewise),
 * numbered in the order they were asked, at most {@value PromptService#CONVERSATION_OUTLINE_MOST}. {@code total}
 * counts them all; {@code position} is where the chat it was asked from sits among them.
 */
public record ConversationOutline(int total, int position, List<Entry> items) {

    /**
     * One question: its 1-based place, its chat, when it was asked, its first words, its star, the name of the chapter
     * that starts at it (null for most), when its user set it aside, a detour (null for most), and the short name its
     * user gave it, listed in place of its first words (null for most).
     */
    public record Entry(int position, long id, Instant createdAt, String prompt, Instant starredAt, String chapter,
            Instant setAsideAt, String questionName) {
    }
}
