package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** A live key without the owner's go-ahead leaves billing off, as no keys at all does: nothing else changes. */
@TestPropertySource(properties = "promptstore.billing.key-id=rzp_live_fake")
class BillingOffTest extends CloudBillingSupport {

    @Test
    void nobodyIsCappedAndNothingCanBeBought() {
        Person me = person();
        fill(me);

        assertThat(save(me, "fourth").statusCode()).isEqualTo(201);
        assertThat(this.<Boolean>account(me, "$.billing")).isFalse();
        assertThat(this.<Object>account(me, "$.chatLimit")).isNull();
        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isFalse();
        assertThat(browser(me, "POST", "/api/account/billing/checkout", "{}").statusCode()).isEqualTo(404);
        // news is still taken in (the keys are there), and about nobody's subscription it changes nothing
        assertThat(webhook("subscription.charged", "sub_x").statusCode()).isEqualTo(200);
        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(204);
    }

    @Test
    void someoneWhoAlreadyPaysCanStillStopAndLeave() {
        Person me = subscriber();
        String subscription = subscriptionOf(me);

        assertThat(browser(me, "POST", "/api/account/billing/cancel", "{}").statusCode()).isEqualTo(200);
        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(204);
        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
    }
}
