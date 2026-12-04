package com.kvn.promptstore.prompt;

/**
 * Outcome of a backup: {@code duplicate} is true when the identical exchange was already stored in the workspace;
 * {@code message} is "Backed up" or "Already backed up".
 */
public record BackupResult(long id, long workspaceId, String workspace, boolean duplicate, String message) {

    public static final String BACKED_UP = "Backed up";
    public static final String ALREADY_BACKED_UP = "Already backed up";

    static BackupResult created(long id, long workspaceId, String workspace) {
        return new BackupResult(id, workspaceId, workspace, false, BACKED_UP);
    }

    static BackupResult duplicate(long id, long workspaceId, String workspace) {
        return new BackupResult(id, workspaceId, workspace, true, ALREADY_BACKED_UP);
    }
}
