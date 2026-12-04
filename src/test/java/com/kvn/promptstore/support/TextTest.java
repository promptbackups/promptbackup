package com.kvn.promptstore.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class TextTest {

    @Test
    void truncateAddsEllipsisWithoutSplittingSurrogates() {
        assertThat(Text.truncate("abcdef", 4)).isEqualTo("abc…");
        assertThat(Text.truncate("short", 10)).isEqualTo("short");
        assertThat(Text.truncate(null, 10)).isNull();
        String emoji = "ab😀cd"; // 😀 occupies indexes 2-3
        assertThat(Text.truncate(emoji, 4)).isEqualTo("ab…");
        assertThat(Text.truncate(emoji, 5)).isEqualTo("ab😀…");
    }

    @Test
    void metaTrimsBlankToNullAndTruncates() {
        assertThat(Text.meta("  gpt-5.1  ", 128)).isEqualTo("gpt-5.1");
        assertThat(Text.meta("   ", 128)).isNull();
        assertThat(Text.meta(null, 128)).isNull();
        String cut = Text.meta("m".repeat(200), 128);
        assertThat(cut).hasSize(128).endsWith("…");
    }

    @Test
    void deriveTitleSkipsFencesAndMarkers() {
        assertThat(Text.deriveTitle("\n\n```java\nint x;\n```\n## *Fix* the `retry` bug\nmore", "content"))
                .isEqualTo("Fix the retry bug");
        assertThat(Text.deriveTitle(null, "> - **Note**: keep _this_")).isEqualTo("Note: keep this");
        assertThat(Text.deriveTitle("   ", "1. First step")).isEqualTo("First step");
        assertThat(Text.deriveTitle("", "   \n  ")).isEqualTo("Untitled note");
        assertThat(Text.deriveTitle("```\nonly code\n```", null)).isEqualTo("only code");
        char[] longLine = new char[300];
        Arrays.fill(longLine, 'w');
        assertThat(Text.deriveTitle(new String(longLine), null)).hasSize(120).endsWith("…");
    }

    @Test
    void tagsNormalisedInFirstSeenOrder() {
        assertThat(Text.normalizeTags(java.util.Arrays.asList("B", null, " a ", "b", ""))).containsExactly("b", "a");
    }

    @Test
    void previewCountsCodePointsLikeSqlLeft() {
        String rockets = "🚀".repeat(300); // 300 code points, 600 UTF-16 units — what left(x, 300) returns
        assertThat(Text.preview(rockets, 300)).isEqualTo(rockets);
        assertThat(Text.preview(rockets + "🚀", 300)).isEqualTo(rockets + Text.ELLIPSIS);
        assertThat(Text.preview("abc", 2)).isEqualTo("ab" + Text.ELLIPSIS);
    }

    @Test
    void longTagIsCutWithoutSplittingASurrogatePair() {
        String tag = "a".repeat(99) + "🚀" + "b";
        assertThat(Text.normalizeTags(java.util.List.of(tag)).getFirst()).isEqualTo("a".repeat(99));
    }
}
