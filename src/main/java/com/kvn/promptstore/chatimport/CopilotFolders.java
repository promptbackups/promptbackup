package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * The VS Code storage folders that hold Copilot chats, as Import from VS Code finds them before it imports: for each
 * folder (by the {@code key} the page gave it) the workspace its chats go to (null for the Agents window, whose chats
 * each name their own) and whether VS Code still shows it; how many folders there are ({@code count}) and how many
 * VS Code no longer shows; the largest session file the import takes ({@code mostBytes}) and the workspace of chats
 * from windows without a folder.
 */
public record CopilotFolders(List<Folder> folders, int count, int notShown, long mostBytes,
        String noFolderWorkspace) {

    public record Folder(String key, String workspace, boolean shown) {
    }

    /** What the page sends: each storage folder that holds a chat session. */
    record Request(List<Given> folders) {
    }

    /**
     * One storage folder: {@code key} names it (its path in the chosen folder), {@code meta} is its workspace.json as
     * read (null when it has none), {@code modified} the date of that file in milliseconds, {@code obsolete} whether
     * VS Code marked the folder obsolete (an untitled workspace deleted).
     */
    record Given(String key, String meta, Long modified, boolean obsolete) {
    }
}
