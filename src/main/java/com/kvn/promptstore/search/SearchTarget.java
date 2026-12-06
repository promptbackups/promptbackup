package com.kvn.promptstore.search;

/**
 * Column names for a searchable table: "primary" is the prompt (or note title), "secondary" the response (or note
 * content); {@code docTsv} is the weighted combination; {@code tagsText} the tags joined as text.
 * {@code substringInFulltext}: full-text also matches case-insensitive substrings (notes, per spec).
 * {@code sortColumn}: newest/oldest ordering column (prompts by creation, notes by last update).
 * {@code hasStars}: rows can be starred ({@code starred_at}). {@code hasContents}: rows are chats, which can hold code
 * blocks, stored media and highlights ({@link ChatContents}).
 */
public record SearchTarget(String alias, String docTsv, String primaryTsv, String secondaryTsv, String primaryText,
        String secondaryText, String tagsText, boolean hasModel, boolean substringInFulltext, String sortColumn,
        boolean hasStars, boolean hasContents) {

    public static final SearchTarget PROMPTS = new SearchTarget("p", "p.doc_tsv", "p.prompt_tsv", "p.response_tsv",
            "p.prompt", "p.response", "pb_join_tags(p.tags)", true, false, "p.created_at", true, true);

    public static final SearchTarget NOTES = new SearchTarget("n", "n.doc_tsv", "n.title_tsv", "n.content_tsv",
            "n.title", "n.content", "pb_join_tags(n.tags)", false, true, "n.updated_at", false, false);
}
