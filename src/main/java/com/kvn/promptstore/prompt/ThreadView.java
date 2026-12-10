package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * The thread an exchange belongs to, in the order it was asked. {@code kind}: "conversation" (the exchanges with the
 * same conversation id in the workspace), "session" (no conversation id: the same AI tool in the same workspace, less
 * than an hour between one exchange and the next) or "single". {@code position} is 1-based within {@code total};
 * {@code items} holds up to {@value PromptRepository#THREAD_REACH} exchanges on each side of this one.
 */
public record ThreadView(String kind, String conversationId, int position, int total, List<Item> items) {

    /**
     * One exchange of the thread: its question (a preview), when it was asked, its star, and the short name its user
     * gave the question (null for most).
     */
    public record Item(long id, Instant createdAt, String prompt, String model, Instant starredAt,
            String questionName) {
    }
}
