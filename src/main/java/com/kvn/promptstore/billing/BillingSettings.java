package com.kvn.promptstore.billing;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The cloud's billing settings. The secrets come from the environment only. Two different questions:
 * {@link #reachable()} (the key pair is there: subscriptions that exist can be read and cancelled) and {@link #on()}
 * (new ones may be sold: the plan and webhook secret too; for a key that takes real money also {@code allowLive}, and
 * the terms it is taken under must be published).
 */
@ConfigurationProperties("promptstore.billing")
public record BillingSettings(@DefaultValue("") String keyId, @DefaultValue("") String keySecret,
        @DefaultValue("") String webhookSecret, @DefaultValue("") String planId,
        @DefaultValue("https://api.razorpay.com/v1") String api, @DefaultValue("49900") int pricePaise,
        @DefaultValue("1000") int freeChats, @DefaultValue("2147483648") long proBytes,
        @DefaultValue("120") int totalCount,
        @DefaultValue("https://app.promptbackups.com/profile.html") String accountUrl,
        @DefaultValue("false") boolean allowLive, @DefaultValue("false") boolean legalPublished) {

    public boolean reachable() {
        return !keyId.isBlank() && !keySecret.isBlank();
    }

    public boolean on() {
        return reachable() && !webhookSecret.isBlank() && !planId.isBlank()
                && (allowLive && legalPublished || keyId.startsWith("rzp_test_"));
    }

    /** Never the secrets, wherever this ends up printed. */
    @Override
    public String toString() {
        return "BillingSettings[on=" + on() + ", planId=" + planId + "]";
    }
}
