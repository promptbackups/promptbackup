package com.kvn.promptstore.savedsearch;

import java.util.List;

/** What to save. Everything but the name is optional and gets the search box's default. */
public record SavedSearchRequest(String name, String view, Long workspaceId, Long notebookId, String q, String mode,
        String scope, String sort, String model, List<String> tags, String from, String to, Boolean starred,
        List<String> contains, String source) {
}
