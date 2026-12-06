package com.kvn.promptstore.savedsearch;

import java.time.LocalDate;
import java.util.List;

/** A checked {@link SavedSearchRequest}: canonical values, ready to store. */
record SavedSearchValues(String name, String view, Long workspaceId, Long notebookId, String q, String mode, String scope,
        String sort, String model, List<String> tags, LocalDate from, LocalDate to, boolean starred,
        List<String> contains, String source) {
}
