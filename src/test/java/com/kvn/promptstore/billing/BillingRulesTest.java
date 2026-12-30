package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The corners of billing: failures half way, abandoned checkouts, calls on top of each other. */
class BillingRulesTest extends CloudBillingSupport {

    private java.net.http.HttpResponse<String> post(Person who, String what) {
        return browser(who, "POST", "/api/account/billing/" + what, "{}");
    }

    private java.net.http.HttpResponse<String> delete(Person who) {
        return browser(who, "DELETE", "/api/account", null);
    }

    /** Cancelled, subscribed again while paid, then the old month ran out and the first charge failed. */
    private Person resubscribedAndFailing(int daysAgo) {
        Person me = pro();
        post(me, "cancel");
        String second = checkout(me);
        RAZORPAY.subs.get(second).status = "authenticated";
        confirm(me, second, FakeRazorpay.KEY_SECRET);
        jdbc.sql("""
                update cloud.subscription set paid_until = now() - interval '1 minute'
                where account_id = ? and id <> ?""").params(me.id(), second).update();
        jdbc.sql("update cloud.subscription set starts_at = now() - make_interval(days => ?) where id = ?")
                .params(daysAgo, second).update();
        RAZORPAY.subs.get(second).status = "pending";
        assertThat(webhook("subscription.pending", second).statusCode()).isEqualTo(200);
        return me;
    }

    @Test
    void aResubscribersFailingFirstChargeKeepsProWhileRazorpayRetries() {
        Person me = resubscribedAndFailing(3);

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(this.<Boolean>account(me, "$.paymentFailed")).isTrue();
    }

    @Test
    void thatGraceEndsAfterFiveDays() {
        assertThat(this.<String>account(resubscribedAndFailing(6), "$.plan")).isEqualTo("free");
    }

    @Test
    void anAbandonedCheckoutExpiresAndIsReconciledHoweverOld() {
        Person me = person();
        String subscription = checkout(me);
        long expireBy = RAZORPAY.subs.get(subscription).expireBy;
        assertThat(expireBy).isBetween(Instant.now().plusSeconds(3600).getEpochSecond(),
                Instant.now().plusSeconds(86_400 + 60).getEpochSecond());
        jdbc.sql("update cloud.subscription set created_at = now() - interval '9 days' where id = ?")
                .param(subscription).update();
        RAZORPAY.subs.get(subscription).status = "expired";

        subscriptions.reconcile();

        assertThat(jdbc.sql("select status from cloud.subscription where id = ?").param(subscription)
                .query(String.class).single()).isEqualTo("expired");
        assertThat(checkout(me)).isNotEqualTo(subscription);
    }

    @Test
    void aRefusedCancelOfAnUnusedCheckoutNeverBlocksDeletion() {
        Person me = person();
        checkout(me);
        RAZORPAY.refuseCancel = true;

        assertThat(delete(me).statusCode()).isEqualTo(204);
    }

    @Test
    void anUnusedCheckoutThatMayStillBeCancelledKeepsTheAccountUntilItIs() {
        Person me = person();
        checkout(me);
        RAZORPAY.failCancel = true;

        assertThat(delete(me).statusCode()).isEqualTo(502);
    }

    @Test
    void aCancellationRazorpayTookButNeverAnsweredIsRecorded() {
        Person me = pro();
        RAZORPAY.failCancel = true;
        RAZORPAY.takeThenFail = true;

        assertThat(post(me, "cancel").statusCode()).isEqualTo(200);

        assertThat(this.<Boolean>account(me, "$.canCancel")).isFalse();
        assertThat(this.<String>account(me, "$.endsOn")).isNotNull();
    }

    @Test
    void whileRazorpayIsBusyNoTransactionIsOpenAndASecondCallIsTurnedAway() throws Exception {
        Person me = person();
        var latch = new CountDownLatch(1);
        int asked = RAZORPAY.requests.size();
        RAZORPAY.hold = latch;
        try {
            var first = CompletableFuture.supplyAsync(() -> post(me, "checkout"));
            for (int i = 0; i < 200 && jdbc.sql("select count(*) from cloud.account where id = ? "
                    + "and billing_busy_until > now()").param(me.id()).query(Long.class).single() == 0; i++) {
                Thread.sleep(25);
            }
            Thread.sleep(200);

            assertThat(post(me, "checkout").statusCode()).isEqualTo(409);
            assertThat(delete(me).statusCode()).isEqualTo(409);
            assertThat(jdbc.sql("select count(*) from pg_stat_activity where datname = current_database() "
                    + "and state = 'idle in transaction'").query(Long.class).single()).isZero();
            latch.countDown();
            assertThat(first.join().statusCode()).isEqualTo(200);
        } finally {
            latch.countDown();
        }
        assertThat(RAZORPAY.requests.size()).isGreaterThan(asked);
        assertThat(post(me, "checkout").statusCode()).as("free again").isEqualTo(200);
    }

    @Test
    void receiptsNeverWaitForAnotherBillingRequest() {
        Person me = subscriber();
        jdbc.sql("update cloud.account set billing_busy_until = now() + interval '1 minute' where id = ?")
                .param(me.id()).update();

        assertThat(browser(me, "GET", "/api/account/billing/payments", null).statusCode()).isEqualTo(200);
    }

    @Test
    void billingRequestsAreLimitedMoreTightlyThanTheRest() {
        Person me = person();

        var statuses = IntStream.range(0, 70)
                .mapToObj(i -> browser(me, "GET", "/api/account/billing", null).statusCode()).toList();

        assertThat(statuses).contains(429);
        assertThat(statuses.subList(0, 20)).containsOnly(200);
        assertThat(browser(me, "GET", "/api/account", null).statusCode()).isEqualTo(200);
    }

    @Test
    void everyReceiptIsListedHoweverMany() {
        Person me = subscriber();
        String subscription = subscriptionOf(me);
        for (int i = 0; i < 104; i++) {
            RAZORPAY.charge(subscription);
        }

        var payments = browser(me, "GET", "/api/account/billing/payments", null);

        assertThat(this.<List<String>>read(payments, "$[*].id")).hasSize(105).doesNotHaveDuplicates();
    }

    private <T> T read(java.net.http.HttpResponse<String> response, String path) {
        return CloudBillingSupport.json(response, path);
    }

    @Test
    void theReceiptPageLoadsNothingFromElsewhereAndHoldsNoData() {
        var page = browser(person(), "GET", "/receipt.html", null);

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("default-src 'self'", "https://promptbackups.com")
                .doesNotContainIgnoringCase("razorpay.com").doesNotContain("unsafe-inline");
        assertThat(browser(person(), "GET", "/receipt.js", null).statusCode()).isEqualTo(200);
    }

    @Test
    void theAccountPageAllowsOnlyWhatItNeeds() {
        var page = browser(person(), "GET", "/profile.html", null);

        assertThat(page.body()).contains("Content-Security-Policy", "default-src 'self'",
                "https://checkout.razorpay.com", "https://www.gstatic.com").doesNotContain("unsafe-eval")
                .doesNotContain("script-src 'self' 'unsafe-inline'");
    }
}
