package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * Search-result row: previews instead of full text; {@code score} is the relevance (null when not ranked).
 * {@code promptSnippet}/{@code responseSnippet} are plain text with {@code [[HL]]…[[/HL]]} markers around hits
 * (null without a query or outside the searched scope). {@code starredAt}: when it was starred, null when not.
 */
public record PromptSummary(long id, long workspaceId, String workspace, String promptPreview, String responsePreview,
        int promptLength, int responseLength, String model, String source, List<String> tags, Instant createdAt,
        Instant updatedAt, Double score, String promptSnippet, String responseSnippet, Instant starredAt) {

    public PromptSummary withSnippets(String prompt, String response) {
        return new PromptSummary(id, workspaceId, workspace, promptPreview, responsePreview, promptLength,
                responseLength, model, source, tags, createdAt, updatedAt, score, prompt, response, starredAt);
    }
}
