package com.kvn.promptstore.workspace;

/** Create/rename body; validation (trim, required, ≤255) happens in {@link WorkspaceService}. */
public record WorkspaceRequest(String name, String description, String path) {
}
