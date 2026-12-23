package com.kvn.promptstore.sync;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A chat ({@code kind} "chat") or a note ("note") on its way from a desktop to the cloud. */
public record SyncItem(String kind, UUID id, String workspace, String notebook, String title, String prompt,
        String response, String content, String model, String source, String conversationId,
        String conversationTitle, List<String> tags, Instant createdAt) {
}
