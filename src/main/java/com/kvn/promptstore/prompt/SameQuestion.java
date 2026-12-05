package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * Every saved answer to the same question as one chat, that chat too, oldest first: a retry ("Try again"), the same
 * question in another AI tool or workspace, or a prompt asked again later. The same question has the same characters
 * besides white space, whatever their case; a question of fewer than {@value PromptRepository#SAME_QUESTION_MIN} of
 * them (such as "continue") means something else in every chat, so it lists the chat alone. {@code total} counts every
 * answer; {@code answers} holds the newest {@value PromptRepository#SAME_QUESTION_LIMIT}, the chat itself always among
 * them.
 */
public record SameQuestion(int total, List<Answer> answers) {

    /** One answer: which chat, where and when it was saved, by which model and AI tool, and its star. */
    public record Answer(long id, long workspaceId, String workspace, String model, String source, Instant createdAt,
            Instant starredAt) {
    }
}
