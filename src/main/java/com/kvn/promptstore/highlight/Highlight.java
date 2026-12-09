package com.kvn.promptstore.highlight;

import java.time.Instant;

/**
 * A passage of a chat someone marked, word for word as the page shows it ({@code quote}), in its question
 * ({@code field} "prompt") or its answer ("response"). {@code prefix} and {@code suffix}: up to
 * {@value HighlightService#MAX_CONTEXT} characters of the text before and after it; {@code position}: where it starts
 * in the shown text (UTF-16 units). The page finds the passage again with these, also when an edit moved it.
 * {@code note}: what its owner wrote about it, or null. {@code kind}: what the passage is to its project, a "decision"
 * (what was settled), a "question" (an open one, still to settle) or a "dead_end" (what was tried or ruled out, not to
 * be tried again); null for a plain highlight. {@code outdatedAt}: when its owner said it no longer holds (a decision
 * replaced or reversed, a question answered, a dead end worth trying again), or null while it holds.
 */
public record Highlight(long id, long promptId, String field, String quote, String prefix, String suffix, int position,
        String note, String kind, Instant outdatedAt, Instant createdAt, Instant updatedAt) {
}
