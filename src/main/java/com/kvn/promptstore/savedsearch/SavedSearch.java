package com.kvn.promptstore.savedsearch;

import java.time.Instant;
import java.util.List;

/**
 * A search kept under a name. {@code view} is "prompts" (answers) or "notes"; {@code workspace} and {@code notebook}
 * name what it is limited to (null: every workspace, every notebook); {@code from} and {@code to} are whole days
 * (yyyy-MM-dd). The other values are the search box's own: mode fulltext, fuzzy, exact or regex; scope all, prompt or
 * response; sort auto, relevance, newest or oldest. {@code contains}: what the chats must hold (code, image, video,
 * audio, highlight; empty for notes). {@code source}: the AI tool that saved the chats (null: every tool, and for
 * notes).
 */
public record SavedSearch(long id, String name, String view, Long workspaceId, String workspace, Long notebookId,
        String notebook, String q, String mode, String scope, String sort, String model, List<String> tags, String from,
        String to, boolean starred, List<String> contains, String source, Instant createdAt) {
}
