package com.kvn.promptstore.trash;

import java.util.List;

/**
 * What a restore did: the chats that came back, and the ids that were no longer in Recently deleted.
 */
public record RestoreResult(List<Restored> restored, List<Long> missing) {

    /**
     * A chat back in its workspace. {@code id} is its id now: the one it had ({@code deletedId}), or, when the same
     * question and answer were saved again meanwhile ({@code merged}), that chat's, which got its star and highlights.
     */
    public record Restored(long deletedId, long id, long workspaceId, String workspace, boolean merged) {
    }
}
