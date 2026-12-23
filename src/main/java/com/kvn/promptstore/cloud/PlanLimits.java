package com.kvn.promptstore.cloud;

import com.kvn.promptstore.billing.BillingSettings;
import com.kvn.promptstore.billing.Subscriptions;
import com.kvn.promptstore.secret.AccountLimits;

/**
 * The limits of the account the current thread works for. With billing off nobody is held to a number of chats: there
 * would be no way to upgrade.
 */
class PlanLimits implements AccountLimits {

    private final Subscriptions subscriptions;
    private final BillingSettings billing;
    private final long freeBytes;

    PlanLimits(Subscriptions subscriptions, BillingSettings billing, long freeBytes) {
        this.subscriptions = subscriptions;
        this.billing = billing;
        this.freeBytes = freeBytes;
    }

    @Override
    public Limits current() {
        var account = Tenant.current().map(schema -> Long.parseLong(schema.substring("acct_".length())));
        if (account.isPresent() && subscriptions.isPro(account.get())) {
            return new Limits(0, billing.proBytes(), "");
        }
        return billing.on()
                ? new Limits(billing.freeChats(), freeBytes, " Upgrade to Pro at " + billing.accountUrl() + ".")
                : new Limits(0, freeBytes, "");
    }
}
