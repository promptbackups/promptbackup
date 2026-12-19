package com.kvn.promptstore.chatimport;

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
