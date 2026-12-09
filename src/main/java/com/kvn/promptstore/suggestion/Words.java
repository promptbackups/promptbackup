package com.kvn.promptstore.suggestion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The words of a text, to find the words an AI tool quotes in a chat whatever lies between them there: markdown (stars,
 * backticks, list marks, a table's bars), white space or punctuation, in any case. The page's wordsOf (app.js) reads
 * them the same way from the chat as it shows it, to mark them where they are.
 */
final class Words {

    /** A word: letters with their marks (accents, vowel signs) and digits. */
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");

    private Words() {
    }

    /** The words of {@code text}, in lower case, in their order; none for null. */
    static List<String> of(String text) {
        List<String> words = new ArrayList<>();
        if (text != null) {
            Matcher m = WORD.matcher(text);
            while (m.find()) {
                words.add(m.group().toLowerCase(Locale.ROOT));
            }
        }
        return words;
    }

    /** Whether {@code words} (at least one) come one after another in {@code text}'s words. */
    static boolean contain(List<String> text, List<String> words) {
        return !words.isEmpty() && Collections.indexOfSubList(text, words) >= 0;
    }
}
