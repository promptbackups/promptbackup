package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * A stored exchange with full, verbatim text; {@code starredAt} is when it was starred (null = not starred);
 * {@code conversationTitle} is the name of its conversation (null when it has none); {@code chapter} the name of the
 * chapter its user started at this question (null for most); {@code remindOn} the day its user wants to come back to
 * it (null for most); {@code setAsideAt} when its user set the question aside, a detour of its conversation (null for
 * most); {@code aiHiddenAt} when its user hid its conversation from AI tools (null for most); {@code aiPinnedAt}
 * when its user pinned its conversation for AI tools (null for most); {@code questionName} the short name its user
 * gave the question, listed in place of its first words (null for most); {@code pinnedAt} when its user pinned its
 * conversation to the top (null for most).
 */
public record PromptEntry(long id, long workspaceId, String workspace, String prompt, String response, String model,
        String source, String conversationId, List<String> tags, Instant createdAt, Instant updatedAt,
        Instant starredAt, String conversationTitle, String chapter, LocalDate remindOn, Instant setAsideAt,
        Instant aiHiddenAt, Instant aiPinnedAt, String questionName, Instant pinnedAt) {
}
