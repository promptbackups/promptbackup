package com.kvn.promptstore.prompt;

import java.util.List;

/** Filter choices for the sidebar: distinct models and tag usage counts. */
public record Facets(List<String> models, List<TagCount> tags) {

    public record TagCount(String tag, long count) {
    }
}
