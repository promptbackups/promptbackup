package com.kvn.promptstore.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class SnippetsTest {

    @Test
    void windowCentresOnFirstMatchWithEllipses() {
        String text = "a".repeat(500) + " NEEDLE " + "b".repeat(500);
        String snippet = Snippets.window(text, Snippets.literal("needle"), 220);
        assertThat(snippet).startsWith("…").endsWith("…").contains("[[HL]]NEEDLE[[/HL]]");
        assertThat(snippet.replace("[[HL]]", "").replace("[[/HL]]", "")).hasSize(222); // 220 + two ellipses
    }

    @Test
    void marksEveryMatchInsideTheWindow() {
        assertThat(Snippets.window("x needle y Needle z", Snippets.literal("needle"), 220))
                .isEqualTo("x [[HL]]needle[[/HL]] y [[HL]]Needle[[/HL]] z");
    }

    @Test
    void noMatchGivesTheHead() {
        assertThat(Snippets.window("abcdef", Snippets.literal("zzz"), 4)).isEqualTo("abcd…");
        assertThat(Snippets.window("abc", null, 10)).isEqualTo("abc");
        assertThat(Snippets.window(null, null, 10)).isEmpty();
    }

    @Test
    void zeroWidthRegexDoesNotLoop() {
        String snippet = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> Snippets.window("abc xx def", Pattern.compile("x*", Pattern.CASE_INSENSITIVE), 220));
        assertThat(snippet).isEqualTo("abc [[HL]]xx[[/HL]] def").doesNotContain("[[HL]][[/HL]]");
    }

    /** Review I2: (.*foo){3}bar backtracks ~n^4 in Java; snippet work must be time-bounded and fall back to the head. */
    @Test
    void catastrophicRegexIsTimeBounded() {
        String text = "foo ".repeat(400) + "end";
        Pattern evil = Pattern.compile("(.*foo){3}bar", Pattern.CASE_INSENSITIVE);
        String snippet = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> Snippets.window(text, evil, 420));
        assertThat(snippet).startsWith("foo foo").doesNotContain("[[HL]]").endsWith("…");
    }

    @Test
    void matchesBeyondTheScanCapAreIgnored() {
        String text = "start " + "y".repeat(Snippets.SCAN_CAP) + " needle";
        assertThat(Snippets.window(text, Snippets.literal("needle"), 20)).startsWith("start ").doesNotContain("[[HL]]");
    }

    @Test
    void tokensHighlightEachWordLongerThanOneChar() {
        assertThat(Snippets.window("kafka a retry topic", Snippets.tokens("kafka a retry"), 220))
                .isEqualTo("[[HL]]kafka[[/HL]] a [[HL]]retry[[/HL]] topic");
        assertThat(Snippets.tokens("a b")).isNull();
    }

    @Test
    void neverSplitsSurrogatePairs() {
        String text = "😀".repeat(300) + "needle" + "😀".repeat(300);
        String snippet = Snippets.window(text, Snippets.literal("needle"), 21);
        assertThat(snippet.codePoints().noneMatch(cp -> Character.isSurrogate((char) cp) && cp < 0x10000)).isTrue();
    }

    private static final String SHA = "ab".repeat(32);

    @Test
    void aStoredPictureVideoOrSoundIsItsWordsNotItsAddress() {
        assertThat(Snippets.pictureWords("Fix ![Picture you added](/api/attachments/" + SHA + "/screen.png) please"))
                .isEqualTo("Fix [Picture you added] please");
        assertThat(Snippets.pictureWords("![a [b] c](</api/attachments/" + SHA.toUpperCase() + "/x.gif> \"t\")"))
                .isEqualTo("[a [b] c]");
        assertThat(Snippets.pictureWords("![](/api/attachments/" + SHA + "/talk.WEBM) ![ ](/api/attachments/" + SHA
                + "/memo.m4a) ![](/api/attachments/" + SHA + ")")).isEqualTo("[video] [audio clip] [image]");
        // a picture on the web, a link to a stored file and text without any stay as they are
        for (String same : new String[] {"![logo](https://example.com/a.png)", "[clip](/api/attachments/" + SHA + ")",
                "![x](/api/attachments/abc/x.png)", "plain", ""}) {
            assertThat(Snippets.pictureWords(same)).isEqualTo(same);
        }
        assertThat(Snippets.pictureWords(null)).isNull();
    }

    @Test
    void wordsForPicturesCostLittleWhateverTheText() {
        String text = "![".repeat(25_000) + "x".repeat(50_000) + "![a](".repeat(10_000);
        long start = System.nanoTime();
        assertThat(Snippets.pictureWords(text)).isEqualTo(text);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    }

    @Test
    void aLongRunOfSpacesInAnAddressCostsLittle() {
        String at = "![a](/api/attachments/" + SHA;
        String spaces = " ".repeat(49_000);
        for (String text : new String[] {"![a](" + spaces + "x", at + spaces + "x", "![a](<" + at.substring(5) + spaces
                + "x", at + "/k.png" + spaces + "x", at + "/k.png \"t\"" + spaces + "x", at + spaces + ">" + spaces
                + "x", at + "/k.png" + "\t \n".repeat(16_000) + "x"}) {
            long start = System.nanoTime();
            assertThat(Snippets.pictureWords(text, Long.MAX_VALUE)).isEqualTo(text);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as(text.substring(0, 20)).isLessThan(Duration.ofMillis(300));
        }
    }

    @Test
    void picturesPastTheDeadlineAreLeftAsTheyAre() {
        String text = "x".repeat(5_000) + "![a](/api/attachments/" + SHA + "/k.png)";
        assertThat(Snippets.pictureWords(text, System.nanoTime() - 1)).isEqualTo(text);
        assertThat(Snippets.pictureWords(text, Long.MAX_VALUE)).endsWith("x[a]");
    }
}
