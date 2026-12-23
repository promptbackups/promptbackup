package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * What one part of an Import from VS Code did. {@code sessions}: the chat sessions it went through; {@code chats}:
 * their requests (with or without an answer) that were added, found already there or skipped ({@code added} + {@code
 * alreadyThere} + {@code skipped}, the last for one that couldn't be stored); {@code completed}: of those already
 * there, chats whose half answer an earlier import saved and this one completed; {@code inProgress}: requests still being
 * answered or waiting for an answer, left for the next import; {@code workspaces}: where the chats went. Sessions not
 * imported, by why: in a format PromptBackup doesn't know ({@code unknownFormat}, a file not named like a session
 * too), {@code damaged} (or failed with an error), too large for now ({@code tooLarge}), {@code empty}, or {@code
 * unreadable} (the page couldn't read the file, which VS Code may have been writing). {@code cutShort}: sessions with a
 * file VS Code was still writing (imported up to where it was cut); {@code cutShortFiles}: the first few of those files;
 * {@code truncated}: chats with a text VS Code shortened when it saved the session; {@code unknownParts}: parts of
 * answers of a kind PromptBackup doesn't know, left out; {@code problems}: the first few other things worth saying.
 */
public record CopilotImportResult(int sessions, int chats, int added, int alreadyThere, int completed, int skipped,
        int inProgress,
        List<String> workspaces, int unknownFormat, int damaged, int tooLarge, int empty, int unreadable,
        int cutShort, List<String> cutShortFiles, int truncated, int unknownParts, List<String> problems) {
}
