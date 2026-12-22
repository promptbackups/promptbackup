package com.kvn.promptstore.chatimport;

import java.util.Arrays;
import java.util.List;

/**
 * Where imported chats came from: its name for people, the saved prompts' source and default workspace (a Claude Code
 * session goes to the workspace of its project folder instead, when it names one; so do the Copilot chats VS Code
 * keeps, see {@link CopilotImportService}).
 */
public enum ChatService {

    CHATGPT("ChatGPT", "chatgpt-export"),
    CLAUDE("Claude", "claude-export"),
    CLAUDE_CODE("Claude Code", "claude-code-import"),
    COPILOT("GitHub Copilot", "copilot-import");

    /**
     * The source of every chat an import or export saved: never a chat an AI tool saved itself while an exchange ran,
     * so another import's chat is never taken for one being imported.
     */
    public static final List<String> SOURCES = Arrays.stream(values()).map(ChatService::source).toList();

    private final String label;
    private final String source;

    ChatService(String label, String source) {
        this.label = label;
        this.source = source;
    }

    public String label() {
        return label;
    }

    public String source() {
        return source;
    }
}
