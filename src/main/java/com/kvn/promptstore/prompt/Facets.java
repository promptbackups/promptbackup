package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * Filter choices for the sidebar: distinct models, tag usage counts and, for chats, how many hold each kind of
 * content ({@code contents}; null for notes).
 */
public record Facets(List<String> models, List<TagCount> tags, ContentCounts contents) {

    public record TagCount(String tag, long count) {
    }

    /** Chats holding code blocks, images, videos, audio clips and highlights: the ids of ContentKind. */
    public record ContentCounts(long code, long image, long video, long audio, long highlight) {
    }
}
