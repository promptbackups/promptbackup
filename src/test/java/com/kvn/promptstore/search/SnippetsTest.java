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

    private static String headline(String text) {
        return Snippets.headlinePictures(text, Long.MAX_VALUE);
    }

    @Test
    void aPictureInAHeadlineIsItsWordsWithWhatWasFoundInThem() {
        String at = "/api/attachments/" + SHA;
        assertThat(headline("Why ![Sunset over the calm [[HL]]sea[[/HL]]](" + at + "/sunset.png) w0"))
                .isEqualTo("Why [Sunset over the calm [[HL]]sea[[/HL]]] w0");
        // one level of [ ] in the words, found words in it too; a title goes, with what was found in it
        assertThat(headline("![a [[[HL]]kite[[/HL]]] c](<" + at.toUpperCase() + "/x.gif> \"[[[HL]]kite[[/HL]]]\")"))
                .isEqualTo("[a [[[HL]]kite[[/HL]]] c]");
        assertThat(headline("[[HL]]Dust[[/HL]]. ![](" + at + "/clip.mp4) ![ ](" + at + "/m.m4a) ![](" + at + ")"))
                .isEqualTo("[[HL]]Dust[[/HL]]. [video] [audio clip] [image]");
        // the words stay plain text, as ts_headline gave them: the page escapes them and marks only [[HL]] pairs
        assertThat(headline("Look ![<img src=x onerror=alert(1)> & \"[[HL]]kite[[/HL]]\"](" + at + "/k.png) done"))
                .isEqualTo("Look [<img src=x onerror=alert(1)> & \"[[HL]]kite[[/HL]]\"] done");
    }

    @Test
    void aPictureCutByTheHeadlineIsItsWordsToo() {
        String at = "/api/attachments/" + SHA;
        String gap = TextSearchSql.FRAGMENT_DELIMITER;
        // ts_headline ends a fragment at a word: after an address, before its ">" or ")"
        assertThat(headline("[[HL]]Dust[[/HL]]. ![](" + at + "/clip.mp4) ![Ocean waves](<" + at + "/waves.wav"))
                .isEqualTo("[[HL]]Dust[[/HL]]. [video] [Ocean waves]");
        // and begins one at a word: in a picture's words; or both, in one fragment
        assertThat(headline("w1 ![](" + at + "/clip.mp4" + gap + "calm [[HL]]sea[[/HL]]](" + at + "/s.png) w2" + gap
                + "Sunset over the [[HL]]calm[[/HL]] sea](" + at + "/s.png"))
                .isEqualTo("w1 [video]" + gap + "calm [[HL]]sea[[/HL]]] w2" + gap + "Sunset over the [[HL]]calm[[/HL]] sea]");
        // an address cut in the middle (the first 50,000 characters are read), as app.js PROMPT_MEDIA_CUT reads it
        assertThat(headline("x ![a](/api/attac")).isEqualTo("x [a]");
        assertThat(headline("x ![](" + at.substring(0, 30))).isEqualTo("x [image]");
    }

    @Test
    void whatIsNotAStoredPictureStaysAsItIsInAHeadline() {
        String at = "/api/attachments/" + SHA;
        String gap = TextSearchSql.FRAGMENT_DELIMITER;
        for (String same : new String[] {"![logo](https://example.com/a.png) [[HL]]x[[/HL]]", "![logo](https://exa",
                "![a](/images/a", "[clip](" + at + ") w", "![x](/api/attachments/abc/x.png)", "w (" + at + ")",
                "calm sea](https://example.com/a.png) w", "a" + gap + "](" + at + ") b", "plain", "", "a" + gap + "b",
                // a fragment that ends in a picture's words: whose picture it is can't be told
                "![Sunset over the [[HL]]calm[[/HL]]"}) {
            assertThat(headline(same)).as(same).isEqualTo(same);
        }
        assertThat(headline(null)).isNull();
    }

    @Test
    void picturesInAHeadlineCostLittleWhateverTheirShape() {
        String at = "/api/attachments/" + SHA;
        String gap = TextSearchSql.FRAGMENT_DELIMITER;
        for (String text : new String[] {("![" + "[y]".repeat(50) + "](" + at + ")").repeat(200),
                ("![" + "[y]".repeat(101) + "](" + at + ")").repeat(100), ("![a kite over the sea](" + at + "/k.png) ")
                .repeat(450), ("calm " + "[y]".repeat(100) + "](" + at + gap).repeat(100), "![" + "[[HL]]".repeat(9_000)
                + "x", ("![" + "[[HL]]y[[/HL]]".repeat(40) + "](" + at + " ").repeat(80), "![a](" + at + " ".repeat(49_000)
                + "x", "![a](<" + at + " ".repeat(49_000) + ">" + " ".repeat(49_000)}) {
            long start = System.nanoTime();
            Snippets.headlinePictures(text, Long.MAX_VALUE);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as(text.substring(0, 20))
                    .isLessThan(Duration.ofMillis(300));
        }
    }

    @Test
    void picturesInAHeadlinePastTheDeadlineAreLeftAsTheyAre() {
        String text = "x".repeat(5_000) + "![a](/api/attachments/" + SHA + "/k.png)";
        assertThat(Snippets.headlinePictures(text, System.nanoTime() - 1)).isEqualTo(text);
        assertThat(headline(text)).endsWith("x[a]");
    }
}
