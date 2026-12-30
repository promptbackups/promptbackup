package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** PBACKUP-40: paying for Pro. Only Razorpay, asked by our server, makes an account Pro. */
class SubscribeTest extends CloudBillingSupport {

    @Test
    void thePriceIsShownBeforeAnythingIsStarted() {
        Person me = person();
        int before = RAZORPAY.subs.size();

        assertThat(this.<Boolean>account(me, "$.billing")).isTrue();
        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isTrue();
        assertThat(this.<Integer>account(me, "$.pricePaise")).isEqualTo(49900);
        assertThat(RAZORPAY.subs).hasSize(before);
    }

    @Test
    void aPaymentRazorpayConfirmsMakesTheAccountProAndShowsReceipts() {
        Person me = person();
        fill(me);
        String subscription = checkout(me);
        assertThat(RAZORPAY.subs.get(subscription).account).isEqualTo(String.valueOf(me.id()));

        RAZORPAY.charge(subscription);
        var confirmed = confirm(me, subscription, FakeRazorpay.KEY_SECRET);

        assertThat(confirmed.statusCode()).isEqualTo(200);
        assertThat(CloudBillingSupport.<String>json(confirmed, "$.plan")).isEqualTo("pro");
        assertThat(this.<String>account(me, "$.renewsOn")).isNotNull();
        assertThat(save(me, "fourth").statusCode()).isEqualTo(201);
        var payments = browser(me, "GET", "/api/account/billing/payments", null);
        assertThat(CloudBillingSupport.<String>json(payments, "$[0].id")).startsWith("pay_");
        assertThat(CloudBillingSupport.<List<String>>json(payments, "$[*].period")).containsExactly("monthly");
        assertThat(CloudBillingSupport.<String>json(payments, "$[0].from")).isNotNull();
        assertThat(CloudBillingSupport.<String>json(payments, "$[0].to")).isNotNull();
        assertThat(CloudBillingSupport.<Boolean>json(payments, "$[0].test")).isTrue();
        // Razorpay's invoice page carries another business's name
        assertThat(payments.body()).doesNotContain("rzp.io");
        assertThat(browser(person(), "GET", "/api/account/billing/payments", null).body()).isEqualTo("[]");
        assertThat(CloudBillingSupport.<List<Integer>>json(payments, "$[*].amountPaise")).containsExactly(49900);
    }

    @Test
    void aClosedOrFailedCheckoutLeavesItFreeAndCanBeTriedAgain() {
        Person me = person();

        String first = checkout(me);
        String again = checkout(me);

        assertThat(again).isEqualTo(first);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isTrue();
    }

    @Test
    void theBrowserAloneNeverGrantsPro() {
        Person me = person();
        String subscription = checkout(me);

        // whatever the signature, Razorpay has no payment: still free
        assertThat(confirm(me, subscription, "guessed").statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        assertThat(confirm(me, subscription, FakeRazorpay.KEY_SECRET).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        // nor can anyone confirm someone else's
        RAZORPAY.charge(subscription);
        assertThat(confirm(person(), subscription, FakeRazorpay.KEY_SECRET).statusCode()).isEqualTo(404);
    }

    @Test
    void aPaymentSignedWithAnotherOfTheAccountsSecretsCountsOnceRazorpayConfirmsIt() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);

        var confirmed = confirm(me, subscription, "another-secret-of-the-same-account");

        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
    }

    @Test
    void aSignedNoticeMakesItProAndAForgedOneChangesNothing() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);

        assertThat(webhook(notice("subscription.charged", subscription), "guessed", "evt_f").statusCode())
                .isEqualTo(400);
        assertThat(send(request("POST", "/internal/razorpay", notice("subscription.charged", subscription)))
                .statusCode()).isEqualTo(400);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");

        // signed over these very bytes: odd spacing and a key-like text must not be rewritten on the way
        assertThat(webhook("subscription.charged", subscription).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
    }

    @Test
    void repeatedAndLateNoticesDoNotChangeAPlanWrongly() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);
        String body = notice("subscription.charged", subscription);
        assertThat(webhook(body, FakeRazorpay.WEBHOOK_SECRET, "evt_same_" + me.id()).statusCode()).isEqualTo(200);
        int asked = RAZORPAY.requests.size();

        assertThat(webhook(body, FakeRazorpay.WEBHOOK_SECRET, "evt_same_" + me.id()).statusCode()).isEqualTo(200);
        assertThat(RAZORPAY.requests).hasSize(asked);
        // an old "halted" arriving late: Razorpay is asked, and it says active
        assertThat(webhook("subscription.halted", subscription).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        // an unknown subscription is ignored
        assertThat(webhook("subscription.charged", "sub_not_ours").statusCode()).isEqualTo(200);
    }

    @Test
    void aNoticeRazorpayCannotBackIsAskedForAgain() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);
        String body = notice("subscription.charged", subscription);
        RAZORPAY.down = true;

        assertThat(webhook(body, FakeRazorpay.WEBHOOK_SECRET, "evt_down_" + me.id()).statusCode()).isEqualTo(502);
        RAZORPAY.down = false;
        assertThat(webhook(body, FakeRazorpay.WEBHOOK_SECRET, "evt_down_" + me.id()).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
    }

    @Test
    void theHourlyPassCatchesALostNotice() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);

        subscriptions.reconcile();

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
    }

    @Test
    void aSecondSubscriptionCannotBeStartedOnTopOfOne() {
        Person me = pro();

        var second = browser(me, "POST", "/api/account/billing/checkout", "{}");

        assertThat(second.statusCode()).isEqualTo(409);
    }

    @Test
    void aPlanAtAnotherPriceIsNeverCharged() {
        RAZORPAY.planAmount = 99900;

        var refused = browser(person(), "POST", "/api/account/billing/checkout", "{}");

        assertThat(refused.statusCode()).isEqualTo(502);
    }

    @Test
    void aTokenNeverReachesBilling() {
        Person me = person();

        assertThat(api(me, "POST", "/api/account/billing/checkout", "{}").statusCode()).isEqualTo(401);
        assertThat(api(me, "GET", "/api/account/billing", null).statusCode()).isEqualTo(401);
    }
}
