package com.kvn.promptstore.billing;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Each account's subscriptions, as Razorpay last reported them. */
public class Subscriptions {

    /**
     * Pro: paid time that hasn't run out (not once Razorpay gave up), a paid subscription that is charging or still
     * retrying, or one waiting for time already paid for to run out (with a day for its first charge).
     */
    private static final String PRO = """
            select exists (select 1 from cloud.subscription where account_id = ? and (
                   status <> 'halted' and paid_until > now()
                or not cancel_at_end and status in ('active', 'pending') and paid_count > 0
                or not cancel_at_end and status = 'authenticated' and starts_at + interval '1 day' > now()))""";

    private final JdbcClient jdbc;

    public Subscriptions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isPro(long account) {
        return jdbc.sql(PRO).param(account).query(Boolean.class).single();
    }
}
