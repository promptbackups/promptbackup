package com.kvn.promptstore.secret;

/** What the account at work may hold, where an edition has plans. */
public interface AccountLimits {

    /** {@code maxChats} and {@code maxBytes}: 0 for no limit; {@code upgrade}: what a refusal adds, "" for nothing. */
    record Limits(long maxChats, long maxBytes, String upgrade) {
    }

    Limits current();
}
