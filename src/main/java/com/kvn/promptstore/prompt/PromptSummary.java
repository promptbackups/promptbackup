package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Search-result row: previews instead of full text; {@code score} is the relevance (null when not ranked).
 * {@code promptSnippet}/{@code responseSnippet} are plain text with {@code [[HL]]…[[/HL]]} markers around hits
 * (null without a query or outside the searched scope). {@code starredAt}: when it was starred, null when not.
 * {@code contents}: what's inside the chat, in search results (null in other lists). {@code remindOn}: the day its user
 * wants to come back to it, null when none.
 */
public record PromptSummary(long id, long workspaceId, String workspace, String promptPreview, String responsePreview,
        int promptLength, int responseLength, String model, String source, List<String> tags, Instant createdAt,
        Instant updatedAt, Double score, String promptSnippet, String responseSnippet, Instant starredAt,
        Contents contents, String conversationTitle, LocalDate remindOn, Instant aiHiddenAt,
        Instant aiPinnedAt) {

    /**
     * What's inside a chat, for the line on its card: its code blocks and their most used languages (at most
     * {@value #LANGUAGES}, most blocks first, unlabelled blocks left out), the images, videos and audio clips it shows
     * (question and answer), and the highlights made in it.
     */
    public record Contents(int codeBlocks, List<String> languages, int images, int videos, int audio, int highlights) {

        public static final int LANGUAGES = 3;
        public static final Contents NONE = new Contents(0, List.of(), 0, 0, 0, 0);
    }

    public PromptSummary withSnippets(String prompt, String response) {
        return new PromptSummary(id, workspaceId, workspace, promptPreview, responsePreview, promptLength,
                responseLength, model, source, tags, createdAt, updatedAt, score, prompt, response, starredAt, contents,
                conversationTitle, remindOn, aiHiddenAt, aiPinnedAt);
    }

    public PromptSummary withContents(Contents inside) {
        return new PromptSummary(id, workspaceId, workspace, promptPreview, responsePreview, promptLength,
                responseLength, model, source, tags, createdAt, updatedAt, score, promptSnippet, responseSnippet,
                starredAt, inside, conversationTitle, remindOn, aiHiddenAt, aiPinnedAt);
    }
}
