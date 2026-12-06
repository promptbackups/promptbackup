package com.kvn.promptstore.prompt;

import java.time.Instant;
import java.util.List;

/**
 * A prompt/response exchange to back up or (partially) update. Identify the workspace by {@code workspace} (name,
 * auto-created; default "default") or {@code workspaceId}. Prompt and response are stored exactly as given.
 * {@code capturedAt} overrides the creation time; {@code workspacePath} fills the workspace's path if it has none.
 * {@code conversationTitle}: the conversation's name in the AI tool (kept only with a {@code conversationId}; at most
 * {@value PromptService#MAX_CONVERSATION_TITLE} characters); an update leaves it alone (see renameConversation).
 */
public record PromptInput(String workspace, Long workspaceId, String prompt, String response, String model,
        String source, List<String> tags, String conversationId, Instant capturedAt, String workspacePath,
        String conversationTitle) {
}
