package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * Filter choices for the sidebar: distinct models, tag usage counts and, for chats, how many hold each kind of
 * content ({@code contents}; null for notes) and which AI tools saved them ({@code sources}, most chats first; empty
 * for notes).
 */
public record Facets(List<String> models, List<TagCount> tags, ContentCounts contents, List<SourceCount> sources) {

    public record TagCount(String tag, long count) {
    }

    /** An AI tool's id (the chats' {@code source}) and how many chats it saved. */
    public record SourceCount(String source, long count) {
    }

    /** Chats holding code blocks, images, videos, audio clips and highlights: the ids of ContentKind. */
    public record ContentCounts(long code, long image, long video, long audio, long highlight) {
    }
}
