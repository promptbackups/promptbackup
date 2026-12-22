package com.kvn.promptstore.chatimport;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Where imported chats came from: its name for people, the saved prompts' source and default workspace (a Claude Code
 * session goes to the workspace of its project folder instead, when it names one; so do the Copilot chats VS Code
 * keeps, see {@link CopilotImportService}).
 */
public enum ChatService {

    CHATGPT("ChatGPT", "chatgpt-export", null, null),
    CLAUDE("Claude", "claude-export", null, null),
    /** Its own: claude-code-mcp (integrations/claude-code/CLAUDE.md asks for it), claude-code-hook (the old Stop hook). */
    CLAUDE_CODE("Claude Code", "claude-code-import", "claude-code-", null),
    /**
     * Its own: copilot-mcp (its instructions ask for it), and "mcp": backup_prompt's source for a backup naming none.
     * Copilot's instructions asked for no source before, so every Copilot backup saved until then is "mcp"; without
     * it, an import would add a second copy of almost every such chat whose text isn't the same to the byte. The cost,
     * accepted: another AI tool that names no source, asking the same question in the same workspace while a Copilot
     * request ran, is taken for Copilot's.
     */
    COPILOT("GitHub Copilot", "copilot-import", "copilot-", "mcp");

    /**
     * The source of every chat an import or export saved: never a chat an AI tool saved itself while an exchange ran,
     * so another import's chat is never taken for one being imported.
     */
    public static final List<String> SOURCES = Arrays.stream(values()).map(ChatService::source).toList();

    private final String label;
    private final String source;
    private final String tools;
    private final String unnamed;

    ChatService(String label, String source, String tools, String unnamed) {
        this.label = label;
        this.source = source;
        this.tools = tools;
        this.unnamed = unnamed;
    }

    public String label() {
        return label;
    }

    public String source() {
        return source;
    }

    /**
     * How the sources of this AI tool's own chats begin, the ones it saves itself while it works (over MCP, by a hook);
     * null for an export. Only such a chat, or one with the {@link #unnamed} source, can stand for one of its imported
     * exchanges: another tool's answer to the same question, or a chat without a source (the API's "manual"), never
     * does.
     */
    public String tools() {
        return tools;
    }

    /**
     * The source this AI tool's own chats have when its backups named none ("mcp" for Copilot, see {@link #COPILOT});
     * null when its own chats always name it.
     */
    public String unnamed() {
        return unnamed;
    }

    /**
     * A regular expression, the same for PostgreSQL's {@code ~} and java.util.regex, matching the lower-case source of
     * every other AI tool's own chats ({@link #tools}, {@link #unnamed}); null when no other AI tool has any. This
     * import never makes such a chat stand for one of its requests, even one holding its text word for word: that
     * tool's own import must still find it there.
     */
    public String otherTools() {
        String others = Arrays.stream(values()).filter(service -> service != this && service.tools != null)
                .flatMap(service -> Stream.concat(Stream.of("^" + literal(service.tools)),
                        Stream.ofNullable(service.unnamed).map(unnamed -> "^" + literal(unnamed) + "$")))
                .collect(Collectors.joining("|"));
        return others.isEmpty() ? null : others;
    }

    /** The text as a regular expression matching just it: a backslash before every character but a letter or digit. */
    private static String literal(String text) {
        return text.replaceAll("[^A-Za-z0-9]", "\\\\$0");
    }
}
