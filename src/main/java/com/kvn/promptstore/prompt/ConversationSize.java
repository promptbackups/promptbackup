package com.kvn.promptstore.prompt;

/**
 * How long a conversation (or session, or a chat alone) has grown, over every question and answer: how many
 * questions, how many characters, and about how many tokens, by the same estimate as "Continue in a new chat" in the
 * page (app.js tokenEstimate: about 4 characters a token in English and code, 2 in other scripts, 1 in Chinese,
 * Japanese and Korean).
 */
public record ConversationSize(int questions, long characters, long tokens) {

    /** The characters of a thread's texts, counted by kind as app.js tokenEstimate counts them. */
    static final class Tally {
        private long ascii;
        private long wide;
        private long other;

        /** Text all in English and code: only its length is needed. */
        void addAscii(long characters) {
            ascii += characters;
        }

        /** Any text, character by character (code points, as the page counts them). */
        void add(String text) {
            for (int i = 0; i < text.length(); ) {
                int c = text.codePointAt(i);
                i += Character.charCount(c);
                if (c < 0x80) {
                    ascii++;
                } else if (wide(c)) {
                    wide++;
                } else {
                    other++;
                }
            }
        }

        /** Chinese, Japanese and Korean, about a token each. */
        private static boolean wide(int c) {
            return c >= 0x2E80 && c <= 0x9FFF || c >= 0xAC00 && c <= 0xD7AF || c >= 0xF900 && c <= 0xFAFF
                    || c >= 0x20000;
        }

        /** {@code ascii/4 + other/2 + wide}, rounded up. */
        ConversationSize size(int questions) {
            return new ConversationSize(questions, ascii + wide + other, (ascii + 2 * other + 4 * wide + 3) / 4);
        }
    }
}
