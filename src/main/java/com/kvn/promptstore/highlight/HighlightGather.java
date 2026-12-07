package com.kvn.promptstore.highlight;

import java.util.List;

/**
 * Every highlight a search of the highlights finds, for one note of them: in the order of their chats (the one asked
 * first first) and, in a chat, of its text (the question's before the answer's); {@code chats}: how many chats they are
 * in.
 */
public record HighlightGather(List<HighlightPage.Item> items, long chats) {
}
