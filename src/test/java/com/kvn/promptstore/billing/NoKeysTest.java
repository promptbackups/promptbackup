package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** No keys at all: nothing can be asked of Razorpay, so an account that may still be charged is not dropped. */
@TestPropertySource(properties = "promptstore.billing.key-id=")
class NoKeysTest extends CloudBillingSupport {

    @Test
    void thereIsNoBillingAndASubscriberIsNotSilentlyForgotten() {
        Person me = subscriber();

        assertThat(webhook("subscription.charged", "sub_x").statusCode()).isEqualTo(404);
        assertThat(browser(me, "POST", "/api/account/billing/cancel", "{}").statusCode()).isEqualTo(404);
        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(502);
        assertThat(browser(person(), "DELETE", "/api/account", null).statusCode()).isEqualTo(204);
    }
}
