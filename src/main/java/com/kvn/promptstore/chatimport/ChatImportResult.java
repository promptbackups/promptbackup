package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * What an import of a history download or a Claude Code session did. {@code service} is "ChatGPT", "Claude",
 * "Claude Code" or "ChatGPT and Claude" (null when the file held no chats); {@code workspace} the workspace(s) used;
 * {@code problems} the first few reasons an exchange was skipped. For a Claude Code session {@code chats} is 1,
 * {@code savedByTool} counts the exchanges Claude Code had saved itself through PromptBackup's connection and
 * {@code inProgress} the last one while the session still runs (the next import adds it); both are part of
 * {@code exchanges}, and 0 for downloads.
 */
public record ChatImportResult(String service, String workspace, int chats, int exchanges, int added,
        int alreadyThere, int skipped, List<String> problems, int savedByTool, int inProgress) {
}
