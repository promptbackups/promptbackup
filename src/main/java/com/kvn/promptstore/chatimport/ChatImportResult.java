package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * What an import of a history download did. {@code service} is "ChatGPT", "Claude" or "ChatGPT and Claude" (null
 * when the file held no chats); {@code workspace} the workspace(s) used; {@code problems} the first few reasons an
 * exchange was skipped.
 */
public record ChatImportResult(String service, String workspace, int chats, int exchanges, int added,
        int alreadyThere, int skipped, List<String> problems) {
}
