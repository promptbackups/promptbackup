package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * What one part of an Import from VS Code did. {@code sessions}: the chat sessions it went through; {@code chats}:
 * their requests with an answer that were saved or found already there ({@code added} + {@code alreadyThere} +
 * {@code skipped}, the last for one that couldn't be stored); {@code inProgress}: requests still being answered,
 * left for the next import; {@code workspaces}: where the chats went. Sessions not imported, by why: in a format
 * PromptBackup doesn't know ({@code unknownFormat}), {@code damaged}, too large for now ({@code tooLarge}),
 * {@code empty}, or {@code unreadable} (the page couldn't read the file, which VS Code may have been writing).
 * {@code cutShort}: sessions whose last line VS Code was still writing (imported up to it); {@code unknownParts}: parts
 * of answers of a kind PromptBackup doesn't know, left out; {@code problems}: the first few things worth saying.
 */
public record CopilotImportResult(int sessions, int chats, int added, int alreadyThere, int skipped, int inProgress,
        List<String> workspaces, int unknownFormat, int damaged, int tooLarge, int empty, int unreadable,
        int cutShort, int unknownParts, List<String> problems) {
}
