package com.kvn.promptstore.note;

import java.util.List;

/**
 * A note to create or (partially) update. Placement: {@code notebookId} (its workspace wins), else {@code notebook}
 * name (default "General") inside {@code workspaceId}/{@code workspace} (default "default"). Content and source
 * prompt are stored verbatim; a blank title is derived from the source prompt or content.
 */
public record NoteInput(String workspace, Long workspaceId, String notebook, Long notebookId, String title,
        String content, List<String> tags, String source, String model, Long sourcePromptId, String sourcePrompt) {

    /** Convenience for simple callers (MCP save_note). */
    public static NoteInput of(String workspace, String notebook, String title, String content, List<String> tags) {
        return new NoteInput(workspace, null, notebook, null, title, content, tags, null, null, null, null);
    }
}
