package com.kvn.promptstore.highlight;

import java.time.Instant;

/**
 * A passage marked in a chat, as it goes with the chat to an AI tool that finds or reads it: its {@code id} (for the
 * AI tool to suggest it no longer holds), its {@code kind} (see {@link Highlight}; null for a plain highlight), whether
 * it is in the question ({@code field} "prompt") or the answer ("response"), its words cut to a length
 * ({@code quoteCut}: how many characters were left out), the user's note (null: none), when it was marked, when its
 * user said it no longer holds (null: it holds) and how many marks its chat has in all ({@code ofChat}).
 */
public record ChatMark(long id, long promptId, String kind, String field, String quote, int quoteCut, String note,
        Instant markedAt, Instant outdatedAt, int ofChat) {
}
