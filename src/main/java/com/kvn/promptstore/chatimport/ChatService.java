package com.kvn.promptstore.chatimport;

import java.util.Arrays;
import java.util.List;

/**
 * Where imported chats came from: its name for people, the saved prompts' source and default workspace (a Claude Code
 * session goes to the workspace of its project folder instead, when it names one; so do the Copilot chats VS Code
 * keeps, see {@link CopilotImportService}).
 */
public enum ChatService {

    CHATGPT("ChatGPT", "chatgpt-export", null),
    CLAUDE("Claude", "claude-export", null),
    /** Its own: claude-code-mcp (integrations/claude-code/CLAUDE.md asks for it), claude-code-hook (the old Stop hook). */
    CLAUDE_CODE("Claude Code", "claude-code-import", "claude-code-"),
    /** Its own: copilot-mcp (backup_prompt's source and integrations/copilot/README.md name it). */
    COPILOT("GitHub Copilot", "copilot-import", "copilot-");

    /**
     * The source of every chat an import or export saved: never a chat an AI tool saved itself while an exchange ran,
     * so another import's chat is never taken for one being imported.
     */
    public static final List<String> SOURCES = Arrays.stream(values()).map(ChatService::source).toList();

    private final String label;
    private final String source;
    private final String tools;

    ChatService(String label, String source, String tools) {
        this.label = label;
        this.source = source;
        this.tools = tools;
    }

    public String label() {
        return label;
    }

    public String source() {
        return source;
    }

    /**
     * How the sources of this AI tool's own chats begin, the ones it saves itself while it works (over MCP, by a hook);
     * null for an export. Only such a chat can stand for one of its imported exchanges: another tool's answer to the
     * same question, or a chat without a source (backup_prompt's "mcp", the API's "manual"), never does.
     */
    public String tools() {
        return tools;
    }
}
