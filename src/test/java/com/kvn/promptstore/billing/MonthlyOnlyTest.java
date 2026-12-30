package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** No yearly plan at Razorpay: only monthly is on sale. */
class MonthlyOnlyTest extends CloudBillingSupport {

    @Test
    void theYearIsNeitherShownNorSold() {
        Person me = person();

        assertThat(this.<Integer>account(me, "$.yearlyPricePaise")).isNull();
        assertThat(browser(me, "POST", "/api/account/billing/checkout", "{\"period\":\"yearly\"}").statusCode())
                .isEqualTo(400);
        assertThat(this.<Boolean>account(me, "$.canSubscribe")).isTrue();
    }
}
