package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Nothing on sale (no plan), but the keys are there: whoever already subscribes can still cancel and delete, and
 * Razorpay's news still arrives.
 */
@TestPropertySource(properties = "promptstore.billing.plan-id=")
class SellingOffTest extends CloudBillingSupport {

    @Test
    void nothingNewCanBeBought() {
        Person me = subscriber();

        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isFalse();
        assertThat(this.<Boolean>account(me, "$.canCancel")).isTrue();
        assertThat(browser(person(), "POST", "/api/account/billing/checkout", "{}").statusCode()).isEqualTo(404);
    }

    @Test
    void cancelStillWorks() {
        Person me = subscriber();
        String subscription = subscriptionOf(me);

        assertThat(browser(me, "POST", "/api/account/billing/cancel", "{}").statusCode()).isEqualTo(200);

        assertThat(RAZORPAY.requests).anyMatch(r -> r.contains(subscription + "/cancel"));
    }

    @Test
    void deletingTheAccountStillStopsBilling() {
        Person me = subscriber();
        String subscription = subscriptionOf(me);

        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(204);

        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
    }

    @Test
    void newsStillArrivesByWebhookAndByTheHourlyPass() {
        Person told = subscriber();
        Person missed = subscriber();
        RAZORPAY.halt(subscriptionOf(told));
        RAZORPAY.halt(subscriptionOf(missed));

        assertThat(webhook("subscription.halted", subscriptionOf(told)).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(told, "$.plan")).isEqualTo("free");
        subscriptions.reconcile();
        assertThat(this.<String>account(missed, "$.plan")).isEqualTo("free");
    }
}
