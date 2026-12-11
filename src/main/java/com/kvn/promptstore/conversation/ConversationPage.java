package com.kvn.promptstore.conversation;

import java.time.Instant;
import java.util.List;

/** One page of the conversations list: every conversation (and session) once, in the order asked for. */
public record ConversationPage(List<Item> items, long total, int page, int size) {

    /**
     * A conversation, as its thread bar shows it: {@code kind} "conversation" (chats with one conversation id in a
     * workspace), "session" (chats without one: the same AI tool, each less than an hour after the one before) or
     * "single" (a question on its own). {@code title} is its newest name (only a conversation has one);
     * {@code question} the start of its first question; {@code firstId} and {@code lastId} its first and last chats;
     * {@code questions} how many chats it has and {@code starred} how many of them are starred; {@code source} the AI
     * tool of its first chat; {@code tags} the tags of its chats, the most used first, at most
     * {@value ConversationRepository#TAGS}; {@code pinnedAt} when its user pinned it to the top (null for most);
     * {@code bytes} the space it takes (its questions and answers, plus its files) and {@code files} how many stored
     * files its chats show, each once: only in Largest first, null in the other orders; {@code chatIds} its chats,
     * the first one first: only in a tidy-up (to delete or move the whole conversation), null otherwise.
     */
    public record Item(String kind, long workspaceId, String workspace, String conversationId, String title,
            String question, long firstId, long lastId, int questions, int starred, String source, Instant startedAt,
            Instant lastAt, List<String> tags, Instant pinnedAt, Long bytes, Integer files, List<Long> chatIds) {
    }

    /**
     * Every chat of the conversations a tidy-up finds, for "Select all": {@code chatIds} (at most
     * {@value ConversationService#TIDY_CHATS_MOST}, whole conversations only), {@code conversations} how many
     * conversations they are, and {@code total} how many the tidy-up finds in all.
     */
    public record ChatIds(List<Long> chatIds, long conversations, long total) {
    }

    /** The conversations pinned to the top in their order (else the newest pin first), and how many there are. */
    public record Pinned(List<Item> items, long total) {
    }
}
