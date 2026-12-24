package com.kvn.promptstore.sync;

import java.time.Instant;

/**
 * What the desktop shows about sync. The token itself is never given out. {@code fixPaymentUrl}: the cloud account
 * page, while its last Pro payment failed; else null. {@code email}: the account signed in to (null for a pasted token);
 * {@code syncedEmail}: the one this computer's chats last went to; {@code chats} and {@code notes}: what turning sync on
 * would upload, counted while it is off. {@code removalUnfinished}: "Remove the cloud copy" has not finished for this
 * account, so turning sync on is not offered as a first upload.
 */
public record SyncStatus(boolean enabled, String url, boolean hasToken, long pending, Instant lastSyncedAt,
        String lastError, String fixPaymentUrl, String email, String syncedEmail, long chats, long notes,
        boolean removalUnfinished) {

    SyncStatus at(String cloud) {
        return new SyncStatus(enabled, cloud, hasToken, pending, lastSyncedAt, lastError, fixPaymentUrl, email,
                syncedEmail, chats, notes, removalUnfinished);
    }
}
