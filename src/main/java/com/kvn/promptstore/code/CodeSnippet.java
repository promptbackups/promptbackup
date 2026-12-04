package com.kvn.promptstore.code;

import java.time.Instant;

/**
 * A code block in the library list. {@code code} is cut at a line end after {@link CodeService#LIST_CHARS} characters
 * ({@code truncated} says so: {@code GET /api/code/{id}} has all of it); {@code lines} counts the whole block.
 * {@code question} is the first line of the question the answer was given to; {@code position} the block's place in
 * the answer (1 = first).
 */
public record CodeSnippet(long id, long promptId, int position, String language, String code, boolean truncated,
        int lines, long workspaceId, String workspace, String question, String model, Instant createdAt,
        boolean starred) {
}
