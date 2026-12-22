package com.kvn.promptstore.attachment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The largest file stored is checked when the app starts: a wrong value says which setting it is and what it may be. */
class AttachmentSettingsTest {

    private static final long GIB = 1L << 30;

    @Test
    void aLimitOfNothingOrPastOneGigabyteStopsTheStartAndSaysWhichSetting() {
        for (long wrong : new long[] {0, -1, GIB + 1, 4L * GIB, Long.MAX_VALUE}) {
            assertThatThrownBy(() -> new AttachmentService(null, null, wrong, 24))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("promptstore.attachments.max-bytes")
                    .hasMessageContaining("PROMPTSTORE_ATTACHMENTS_MAX_BYTES")
                    .hasMessageContaining(Long.toString(wrong))
                    .hasMessageContaining("1073741824");
        }
    }

    @Test
    void aLimitFromOneByteToOneGigabyteIsTaken() {
        for (long right : new long[] {1, 104_857_600, GIB}) {
            assertThatCode(() -> new AttachmentService(null, null, right, 24)).doesNotThrowAnyException();
        }
    }
}
