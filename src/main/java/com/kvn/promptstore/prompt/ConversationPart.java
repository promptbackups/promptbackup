package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * A conversation read word for word, one part at a time (the MCP tool get_conversation), so an AI tool can pick up an
 * earlier conversation from any AI tool. {@code kind}: "conversation" (a conversation id), "session" (none: the same
 * AI tool, less than an hour between one question and the next) or "single"; {@code title} its newest name (only a
 * conversation has one); {@code source} the AI tool of its first question; {@code questions} how many it has. The part
 * holds the questions {@code from} to {@code to} (1-based) and {@code next} is where the next part starts (null at
 * the end). {@code aiHidden}: the chat it was read from is hidden from AI tools (with its conversation);
 * {@code aiPinned}: pinned for AI tools (with its conversation); {@code pinned}: pinned to the top (with its
 * conversation).
 */
public record ConversationPart(String kind, String conversationId, String title, String workspace, String source,
        int questions, Instant startedAt, Instant lastAt, int from, int to, Integer next, List<Turn> items,
        boolean aiHidden, boolean aiPinned, boolean pinned) {

    /**
     * A question and its answer, whole unless they alone are longer than a part: {@code promptCut} and
     * {@code responseCut} are how many characters were left out at the end; {@code chapter} the name of the chapter
     * its user started at this question (null for most); {@code setAsideAt} when its user set it aside, a detour of
     * the conversation (null for most); {@code questionName} the short name its user gave it (null for most).
     */
    public record Turn(int position, long id, Instant createdAt, String model, Instant starredAt, String prompt,
            String response, int promptCut, int responseCut, String chapter, Instant setAsideAt,
            String questionName) {
    }
}
