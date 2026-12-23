package com.kvn.promptstore.sync;

import java.time.Instant;

/** What the desktop shows about sync. The token itself is never given out. */
public record SyncStatus(boolean enabled, String url, boolean hasToken, long pending, Instant lastSyncedAt,
        String lastError) {
}
