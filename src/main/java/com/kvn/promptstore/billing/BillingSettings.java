package com.kvn.promptstore.billing;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The cloud's billing settings. The secrets come from the environment only. Two different questions:
 * {@link #reachable()} (the key pair is there: subscriptions that exist can be read and cancelled) and {@link #on()}
 * (new ones may be sold: the plan and webhook secret too, and {@code allowLive} for a key that takes real money).
 */
@ConfigurationProperties("promptstore.billing")
public record BillingSettings(@DefaultValue("") String keyId, @DefaultValue("") String keySecret,
        @DefaultValue("") String webhookSecret, @DefaultValue("") String planId,
        @DefaultValue("") String yearlyPlanId, @DefaultValue("399900") int yearlyPricePaise,
        @DefaultValue("https://api.razorpay.com/v1") String api, @DefaultValue("49900") int pricePaise,
        @DefaultValue("1000") int freeChats, @DefaultValue("2147483648") long proBytes,
        @DefaultValue("120") int totalCount,
        @DefaultValue("https://app.promptbackups.com/profile.html") String accountUrl,
        @DefaultValue("false") boolean allowLive) {

    public boolean reachable() {
        return !keyId.isBlank() && !keySecret.isBlank();
    }

    public boolean on() {
        return reachable() && !webhookSecret.isBlank() && !planId.isBlank()
                && (allowLive || testKey());
    }

    /** Payments made with a test key take no money. */
    boolean testKey() {
        return keyId.startsWith("rzp_test_");
    }

    /** Whether the year can be bought too: it needs a Razorpay plan of its own. */
    public boolean yearlyOn() {
        return on() && !yearlyPlanId.isBlank();
    }

    String planId(Period period) {
        return period == Period.YEARLY ? yearlyPlanId : planId;
    }

    int pricePaise(Period period) {
        return period == Period.YEARLY ? yearlyPricePaise : pricePaise;
    }

    /** {@link #totalCount} is in months: a yearly subscription runs as long as a monthly one. */
    int cycles(Period period) {
        return period == Period.YEARLY ? Math.max(1, totalCount / 12) : totalCount;
    }

    /** Never the secrets, wherever this ends up printed. */
    @Override
    public String toString() {
        return "BillingSettings[on=" + on() + ", planId=" + planId + ", yearlyPlanId=" + yearlyPlanId + "]";
    }
}
