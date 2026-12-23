package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** How much one import keeps is checked when the app starts: a wrong value says which setting it is. */
class ChatImportSettingsTest {

    @Test
    void noBytesOfPicturesStopsTheStartAndSaysWhichSetting() {
        for (long wrong : new long[] {0, -1, Long.MIN_VALUE}) {
            assertThatThrownBy(() -> new ChatImportService(null, null, null, null, wrong, 50_000))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("promptstore.import.max-media-bytes")
                    .hasMessageContaining("PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES")
                    .hasMessageContaining(Long.toString(wrong));
        }
    }

    @Test
    void noPictureFilesStopsTheStartAndSaysWhichSetting() {
        for (int wrong : new int[] {0, -1}) {
            assertThatThrownBy(() -> new ChatImportService(null, null, null, null, 1L << 34, wrong))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("promptstore.import.max-media-files")
                    .hasMessageContaining("PROMPTSTORE_IMPORT_MAX_MEDIA_FILES")
                    .hasMessageContaining(Integer.toString(wrong));
        }
    }

    /** The pictures ChatGPT made that a chat left out are said with the limit that left them out. */
    @Test
    void picturesMadePastALimitNameThatLimit() {
        ChatGptFiles.Limits limits = new ChatGptFiles.Limits(100_000, 2_000, 8_000_000);
        assertThat(ChatImportService.leftOutNote("Chat \"Kites\"", new ChatGptFiles.LeftOut(3, 0), limits))
                .isEqualTo("Chat \"Kites\": 3 pictures ChatGPT made weren't kept, past the most one import keeps "
                        + "(2,000 in a chat)");
        assertThat(ChatImportService.leftOutNote("A chat", new ChatGptFiles.LeftOut(0, 1), limits))
                .isEqualTo("A chat: 1 picture ChatGPT made wasn't kept, past the most one import keeps (100,000 in a "
                        + "download)");
        assertThat(ChatImportService.leftOutNote("A chat", new ChatGptFiles.LeftOut(2, 5), limits))
                .isEqualTo("A chat: 7 pictures ChatGPT made weren't kept, past the most one import keeps (2,000 in a "
                        + "chat, 100,000 in a download)");
    }

    @Test
    void anyLimitAboveNothingIsTaken() {
        assertThatCode(() -> new ChatImportService(null, null, null, null, 1, 1)).doesNotThrowAnyException();
        assertThatCode(() -> new ChatImportService(null, null, null, null, Long.MAX_VALUE, Integer.MAX_VALUE))
                .doesNotThrowAnyException();
    }
}
