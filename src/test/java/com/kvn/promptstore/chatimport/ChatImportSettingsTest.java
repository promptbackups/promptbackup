package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** How much one import keeps is checked when the app starts: a wrong value says which setting it is. */
class ChatImportSettingsTest {

    @Test
    void noBytesOfPicturesStopsTheStartAndSaysWhichSetting() {
        for (long wrong : new long[] {0, -1, Long.MIN_VALUE}) {
            assertThatThrownBy(() -> new ChatImportService(null, null, null, wrong, 50_000))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("promptstore.import.max-media-bytes")
                    .hasMessageContaining("PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES")
                    .hasMessageContaining(Long.toString(wrong));
        }
    }

    @Test
    void noPictureFilesStopsTheStartAndSaysWhichSetting() {
        for (int wrong : new int[] {0, -1}) {
            assertThatThrownBy(() -> new ChatImportService(null, null, null, 1L << 34, wrong))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("promptstore.import.max-media-files")
                    .hasMessageContaining("PROMPTSTORE_IMPORT_MAX_MEDIA_FILES")
                    .hasMessageContaining(Integer.toString(wrong));
        }
    }

    @Test
    void anyLimitAboveNothingIsTaken() {
        assertThatCode(() -> new ChatImportService(null, null, null, 1, 1)).doesNotThrowAnyException();
        assertThatCode(() -> new ChatImportService(null, null, null, Long.MAX_VALUE, Integer.MAX_VALUE))
                .doesNotThrowAnyException();
    }
}
