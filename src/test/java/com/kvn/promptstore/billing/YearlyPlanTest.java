package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Pro paid by the year: the same Pro, another Razorpay plan. */
@TestPropertySource(properties = "promptstore.billing.yearly-plan-id=" + FakeRazorpay.YEARLY_PLAN)
class YearlyPlanTest extends CloudBillingSupport {

    private static final String YEARLY = "{\"period\":\"yearly\"}";
    private static final String MONTHLY = "{\"period\":\"monthly\"}";

    private Person yearly() {
        Person me = person();
        String subscription = checkout(me, YEARLY);
        RAZORPAY.charge(subscription);
        assertThat(confirm(me, subscription, FakeRazorpay.KEY_SECRET).statusCode()).isEqualTo(200);
        return me;
    }

    @Test
    void bothPricesAreShown() {
        Person me = person();

        assertThat(this.<Integer>account(me, "$.pricePaise")).isEqualTo(49900);
        assertThat(this.<Integer>account(me, "$.yearlyPricePaise")).isEqualTo(399900);
        assertThat(this.<String>account(me, "$.period")).isNull();
    }

    @Test
    void aYearsReceiptSaysYearly() {
        var payments = browser(yearly(), "GET", "/api/account/billing/payments", null);

        assertThat(CloudBillingSupport.<List<String>>json(payments, "$[*].period")).containsExactly("yearly");
        assertThat(CloudBillingSupport.<List<Integer>>json(payments, "$[*].amountPaise")).containsExactly(399900);
    }

    @Test
    void whatFreeHoldsIsShownOnEveryPlan() {
        Person free = person();
        Person pro = yearly();

        for (Person me : new Person[] {free, pro}) {
            assertThat(this.<Integer>account(me, "$.freeChatLimit")).isEqualTo(3);
            assertThat(this.<Number>account(me, "$.freeStorageBytes").longValue()).isPositive();
        }
        assertThat(browser(free, "GET", "/profile.html", null).body())
                .contains("card-free", "card-monthly", "card-yearly", "/legal/refunds", "/profile.css");
        assertThat(browser(free, "GET", "/profile.css", null).statusCode()).isEqualTo(200);
    }

    @Test
    void payingForAYearGivesProForAYear() {
        Person me = yearly();

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(this.<String>account(me, "$.period")).isEqualTo("yearly");
        assertThat(Instant.parse(this.<String>account(me, "$.renewsOn")))
                .isAfter(Instant.now().plus(Duration.ofDays(360)));
        var sub = RAZORPAY.subs.get(subscriptionOf(me));
        assertThat(sub.plan).isEqualTo(FakeRazorpay.YEARLY_PLAN);
        assertThat(sub.cycles).isEqualTo(10); // as long as 120 months
        var payments = browser(me, "GET", "/api/account/billing/payments", null);
        assertThat(CloudBillingSupport.<List<Integer>>json(payments, "$[*].amountPaise")).containsExactly(399900);
    }

    @Test
    void monthlyIsWhatYouGetUnlessYouAskForAYear() {
        Person me = pro();

        assertThat(this.<String>account(me, "$.period")).isEqualTo("monthly");
        assertThat(RAZORPAY.subs.get(subscriptionOf(me)).plan).isEqualTo(FakeRazorpay.PLAN);
        assertThat(RAZORPAY.subs.get(subscriptionOf(me)).cycles).isEqualTo(120);
    }

    @Test
    void anUnusedMonthlyCheckoutIsNeverOfferedToSomeoneWhoPicksTheYear() {
        Person me = person();
        String monthly = checkout(me, MONTHLY);

        String yearly = checkout(me, YEARLY);

        assertThat(yearly).isNotEqualTo(monthly);
        assertThat(RAZORPAY.subs.get(monthly).status).isEqualTo("cancelled");
        assertThat(checkout(me, YEARLY)).isEqualTo(yearly);
    }

    @Test
    void goingFromMonthlyToYearlyStartsWhenThePaidMonthEnds() {
        Person me = pro();
        assertThat(browser(me, "POST", "/api/account/billing/checkout", YEARLY).statusCode()).isEqualTo(409);
        assertThat(browser(me, "POST", "/api/account/billing/cancel", "{}").statusCode()).isEqualTo(200);
        Instant ends = Instant.parse(this.<String>account(me, "$.endsOn"));

        var sub = RAZORPAY.subs.get(checkout(me, YEARLY));

        assertThat(sub.plan).isEqualTo(FakeRazorpay.YEARLY_PLAN);
        assertThat(sub.startAt).isEqualTo(ends.getEpochSecond());
    }

    @Test
    void cancellingAYearKeepsProUntilItEnds() {
        Person me = yearly();

        assertThat(browser(me, "POST", "/api/account/billing/cancel", "{}").statusCode()).isEqualTo(200);

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(Instant.parse(this.<String>account(me, "$.endsOn")))
                .isAfter(Instant.now().plus(Duration.ofDays(360)));
    }

    @Test
    void aYearlyPlanAtAnotherPriceOrPeriodIsNeverCharged() {
        RAZORPAY.yearlyAmount = 499900;
        assertThat(browser(person(), "POST", "/api/account/billing/checkout", YEARLY).statusCode()).isEqualTo(502);
        RAZORPAY.yearlyAmount = 399900;
        RAZORPAY.yearlyPeriod = "monthly";
        assertThat(browser(person(), "POST", "/api/account/billing/checkout", YEARLY).statusCode()).isEqualTo(502);
    }

    @Test
    void anUnknownPeriodIsRefused() {
        assertThat(browser(person(), "POST", "/api/account/billing/checkout", "{\"period\":\"weekly\"}").statusCode())
                .isEqualTo(400);
    }
}
