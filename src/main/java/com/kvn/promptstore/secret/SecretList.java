package com.kvn.promptstore.secret;

import java.util.List;

/**
 * What the check found: newest chats first, at most {@link SecretService#LIST_MAX}; {@code total} and {@code answers}
 * (how many chats) count everything, {@code pending} the chats still waiting to be checked in the background.
 */
public record SecretList(List<SecretItem> items, long total, long answers, long pending) {

    /** The sidebar's count: how many were found, in how many chats, and how many chats are still to check. */
    public record Summary(long count, long answers, long pending) {
    }

    /** What blanking out did: values replaced, chats changed, and findings skipped (gone, or the text changed). */
    public record Redacted(int removed, int answers, int skipped) {
    }
}
