package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChatGptMediaTest {

    @Test
    void aTextAlternativeIsOneLineThatAPictureCanHold() {
        assertThat(ChatGptMedia.alt("A red kite\nover [green]\thills `at` dusk ")).isEqualTo(
                "A red kite over (green) hills 'at' dusk");
        assertThat(ChatGptMedia.alt(null)).isEmpty();
        assertThat(ChatGptMedia.alt("a\u0000b\uE000c")).isEqualTo("a b c");
    }

    @Test
    void whatMarkdownWouldReadAsAnEscapeOrAFormulaIsWrittenSoItStays() {
        // markdown.js drops "\]" (it ends nothing), "\*", "$$…$$" and "$…$" from a picture's words
        assertThat(ChatGptMedia.alt("C:\\Users\\me\\")).isEqualTo("C:\uFF3CUsers\uFF3Cme\uFF3C");
        assertThat(ChatGptMedia.alt("costs $$5 or $$$")).isEqualTo("costs \uFF04\uFF045 or \uFF04\uFF04\uFF04");
        assertThat(ChatGptMedia.alt("a $E=mc^2$ poster")).isEqualTo("a \uFF04E=mc^2\uFF04 poster");
        assertThat(ChatGptMedia.alt("$x^2$ and $5")).isEqualTo("\uFF04x^2\uFF04 and \uFF045");
        assertThat(ChatGptMedia.alt("price $5 or $x$")).isEqualTo("price \uFF045 or \uFF04x\uFF04");
        assertThat(ChatGptMedia.alt("inline \\(x\\) and display \\[x\\]"))
                .isEqualTo("inline \uFF3C(x\uFF3C) and display \uFF3C(x\uFF3C)");
    }

    @Test
    void aPointerNoDownloadHoldsIsMissingOnceHoweverOftenItIsShown() {
        ChatGptMedia media = new ChatGptMedia(ChatGptFiles.NONE, null, new ChatGptMedia.Limits(1, 1));
        ChatGptExport.Media web = new ChatGptExport.Media(ChatGptExport.Kind.PICTURE, null, "a", null, null,
                "https://x.test/y.png");
        ChatGptExport.Media other = new ChatGptExport.Media(ChatGptExport.Kind.PICTURE, null, "b", null, null,
                "https://x.test/z.png");
        ChatGptExport.Media voice = new ChatGptExport.Media(ChatGptExport.Kind.VOICE, null, "c", null, null,
                "https://x.test/v.wav");
        media.keep(java.util.List.of(web, other, web), "Chat", problem -> { });
        media.keep(java.util.List.of(web, voice), "Chat", problem -> { });
        assertThat(media.missing).isEqualTo(2);
    }

    @Test
    void aLongPromptIsCut() {
        String alt = ChatGptMedia.alt("\uD83D\uDE02".repeat(600));
        assertThat(alt.codePointCount(0, alt.length())).isEqualTo(ChatGptMedia.ALT_MOST);
        assertThat(alt).endsWith("\uD83D\uDE02\u2026");
    }

    @Test
    void sizesAreSaidPlainly() {
        assertThat(ChatGptMedia.size(1)).isEqualTo("1 byte");
        assertThat(ChatGptMedia.size(1023)).isEqualTo("1023 bytes");
        assertThat(ChatGptMedia.size(1024)).isEqualTo("1 KB");
        assertThat(ChatGptMedia.size(100L * 1024 * 1024)).isEqualTo("100 MB");
        assertThat(ChatGptMedia.size(100L * 1024 * 1024 + 1)).isEqualTo("101 MB");
    }
}
