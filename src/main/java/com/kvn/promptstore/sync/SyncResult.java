package com.kvn.promptstore.sync;

import java.util.List;
import java.util.UUID;

/** What the cloud did with a batch: {@code done} need not be sent again; {@code failed} are tried next time. */
public record SyncResult(List<UUID> done, List<Failed> failed) {

    public record Failed(UUID id, String message) {
    }
}
