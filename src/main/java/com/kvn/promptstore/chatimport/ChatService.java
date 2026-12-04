package com.kvn.promptstore.chatimport;

/** Where a history download came from: its name for people, the saved prompts' source and default workspace. */
public enum ChatService {

    CHATGPT("ChatGPT", "chatgpt-export"),
    CLAUDE("Claude", "claude-export");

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
