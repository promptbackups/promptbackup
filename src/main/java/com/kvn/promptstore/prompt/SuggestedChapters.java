package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * Where a conversation (or session) turns to a new topic, as Split into chapters finds it (see {@link ChapterSplit}),
 * from its first {@value PromptService#CHAPTER_SPLIT_MOST} questions. {@code questions} counts them all; {@code found}
 * is how many chapters the split found; {@code chapters} the ones to start, none where a chapter already starts or
 * is about to (fewer than {@value ChapterSplit#MIN_CHAPTER} questions away).
 */
public record SuggestedChapters(int questions, int found, List<Chapter> chapters) {

    /** A chapter to start: the 1-based place of its first question, that question's chat, and the chapter's name. */
    public record Chapter(int position, long id, String name) {
    }
}
