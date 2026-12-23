package com.kvn.promptstore.sync;

import java.util.List;
import java.util.UUID;

/** What the cloud did with a batch: {@code done} need not be sent again; {@code failed} are tried next time. */
public record SyncResult(List<UUID> done, List<Failed> failed) {

    /** {@code code}: {@code "chat_limit"} when the plan has no room for another chat, else null. */
    public record Failed(UUID id, String message, String code) {

        public Failed(UUID id, String message) {
            this(id, message, null);
        }
    }
}
