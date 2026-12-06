package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * "Find in this conversation": the exchanges of a thread (its conversation, or its session), all of it however long,
 * whose question or answer holds every one of {@code terms} (the words and "quoted phrases" looked for, ignoring case),
 * in the order they were asked. {@code matches} counts them all; {@code items} holds the first
 * {@value PromptService#FIND_LIMIT}.
 */
public record ThreadFind(List<String> terms, long matches, List<Item> items) {

    /**
     * One exchange that has the words: its 1-based {@code position} in the whole thread (as in the thread bar), its
     * question (a preview), a snippet of its answer with the words between {@code [[HL]]} and {@code [[/HL]]} (null
     * when only the question has them) and its star.
     */
    public record Item(long id, int position, Instant createdAt, String prompt, String snippet, Instant starredAt) {
    }
}
