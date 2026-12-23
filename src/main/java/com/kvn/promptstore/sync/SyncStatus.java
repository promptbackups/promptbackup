package com.kvn.promptstore.sync;

import java.time.Instant;

/**
 * What the desktop shows about sync. The token itself is never given out. {@code fixPaymentUrl}: the cloud account
 * page, while its last Pro payment failed; else null.
 */
public record SyncStatus(boolean enabled, String url, boolean hasToken, long pending, Instant lastSyncedAt,
        String lastError, String fixPaymentUrl) {
}
