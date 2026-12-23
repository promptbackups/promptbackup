package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** PBACKUP-41: cancelling keeps what was paid for and every chat; deleting an account stops billing first. */
class CancelTest extends CloudBillingSupport {

    private java.net.http.HttpResponse<String> cancel(Person who) {
        return browser(who, "POST", "/api/account/billing/cancel", "{}");
    }

    /** As if the paid month had ended. */
    private void monthPasses(Person who) {
        jdbc.sql("update cloud.subscription set paid_until = now() - interval '1 minute' where account_id = ?")
                .param(who.id()).update();
    }

    private long cancelCalls(String subscription) {
        return RAZORPAY.requests.stream().filter(r -> r.startsWith("POST /v1/subscriptions/" + subscription
                + "/cancel")).count();
    }

    @Test
    void cancellingStopsTheNextChargeAndKeepsProToTheEndOfTheMonth() {
        Person me = pro();
        String subscription = subscriptionOf(me);

        var cancelled = cancel(me);

        assertThat(cancelled.statusCode()).isEqualTo(200);
        assertThat(RAZORPAY.requests).anyMatch(r -> r.contains(subscription + "/cancel")
                && r.contains("\"cancel_at_cycle_end\":true"));
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(this.<String>account(me, "$.endsOn")).isNotNull();
        assertThat(this.<Object>account(me, "$.renewsOn")).isNull();
        assertThat(this.<Boolean>account(me, "$.canCancel")).isFalse();
        assertThat(cancel(me).statusCode()).isEqualTo(409);
        assertThat(cancelCalls(subscription)).isEqualTo(1);
    }

    @Test
    void afterThatDateItIsFreeWithEveryChatStillThere() {
        Person me = pro();
        fill(me);
        save(me, "fourth");
        cancel(me);

        monthPasses(me);

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        assertThat(api(me, "GET", "/api/prompts", null).body()).contains("\"totalElements\":4");
        assertThat(api(me, "GET", "/api/prompts?q=fourth", null).body()).contains("fourth");
        assertThat(browser(me, "GET", "/api/account/export", null).statusCode()).isEqualTo(200);
        assertThat(save(me, "fifth").statusCode()).isEqualTo(402);
    }

    @Test
    void subscribingAgainWhileStillPaidStartsChargingWhenThatRunsOut() {
        Person me = pro();
        String first = subscriptionOf(me);
        cancel(me);
        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isTrue();

        var again = browser(me, "POST", "/api/account/billing/checkout", "{}");

        assertThat(again.statusCode()).isEqualTo(200);
        String second = CloudBillingSupport.json(again, "$.subscriptionId");
        assertThat(second).isNotEqualTo(first);
        assertThat(RAZORPAY.subs.get(second).startAt).isEqualTo(RAZORPAY.subs.get(first).currentEnd);
        // the mandate is agreed: nothing charged yet, Pro carries on
        RAZORPAY.subs.get(second).status = "authenticated";
        assertThat(confirm(me, second, FakeRazorpay.KEY_SECRET).statusCode()).isEqualTo(200);
        assertThat(this.<String>account(me, "$.renewsOn")).isNotNull();
        assertThat(this.<Object>account(me, "$.endsOn")).isNull();
        monthPasses(me);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
    }

    @Test
    void cancellingWhileAPaymentIsFailingEndsAtOnce() {
        Person me = pro();
        String subscription = subscriptionOf(me);
        monthPasses(me);
        RAZORPAY.fail(subscription);

        assertThat(cancel(me).statusCode()).isEqualTo(200);

        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
    }

    @Test
    void aCancellationRazorpayDidNotTakeIsSaidSo() {
        Person me = pro();
        RAZORPAY.down = true;

        var refused = cancel(me);

        assertThat(refused.statusCode()).isEqualTo(502);
        assertThat(this.<Boolean>account(me, "$.canCancel")).isTrue();
    }

    @Test
    void deletingTheAccountCancelsTheSubscriptionFirst() {
        Person me = pro();
        String subscription = subscriptionOf(me);

        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(204);

        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
        assertThat(jdbc.sql("select count(*) from cloud.account where id = ?").param(me.id()).query(Long.class)
                .single()).isZero();
        // a late notice about it is ignored
        assertThat(webhook("subscription.cancelled", subscription).statusCode()).isEqualTo(200);
    }

    @Test
    void anAccountCancelledEarlierCanBeDeletedAtOnce() {
        Person me = pro();
        String subscription = subscriptionOf(me);
        cancel(me);

        assertThat(browser(me, "DELETE", "/api/account", null).statusCode()).isEqualTo(204);

        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
    }

    @Test
    void whenTheSubscriptionCannotBeCancelledTheAccountIsKept() {
        Person me = pro();
        fill(me);
        RAZORPAY.down = true;

        var refused = browser(me, "DELETE", "/api/account", null);

        assertThat(refused.statusCode()).isEqualTo(502);
        assertThat(refused.body()).contains("account was not deleted");
        assertThat(api(me, "GET", "/api/prompts", null).body()).contains("\"totalElements\":3");
    }
}
