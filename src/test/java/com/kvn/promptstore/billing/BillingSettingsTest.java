package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Real money only once the owner allows it and the terms it is taken under are published. */
class BillingSettingsTest {

    private static BillingSettings settings(String key, boolean allowLive, boolean legalPublished) {
        return new BillingSettings(key, "secret", "hook", "plan_x", "http://x", 49900, 1000, 1, 120, "http://x",
                allowLive, legalPublished);
    }

    @Test
    void liveKeysNeedBothTheGoAheadAndPublishedTerms() {
        assertThat(settings("rzp_live_a", true, false).on()).isFalse();
        assertThat(settings("rzp_live_a", false, true).on()).isFalse();
        assertThat(settings("rzp_live_a", true, true).on()).isTrue();
        assertThat(settings("rzp_test_a", false, false).on()).isTrue();
        assertThat(settings("rzp_live_a", true, false).reachable()).isTrue();
    }
}
