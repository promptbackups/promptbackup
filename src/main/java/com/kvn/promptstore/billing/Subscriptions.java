package com.kvn.promptstore.billing;

import com.kvn.promptstore.web.BadGatewayException;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each account's subscriptions. What is stored here only ever comes from asking Razorpay: a payment in the browser or a
 * webhook merely says when to ask, so late, repeated and out-of-order news can't leave a wrong plan behind.
 */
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

    /** Never charges again. */
    private static final Set<String> OVER = Set.of("cancelled", "completed", "expired");
    /** Agreed to and will charge: a second one must not be started beside it. */
    private static final Set<String> RUNNING = Set.of("authenticated", "active", "pending", "paused");

    private static final Logger log = LoggerFactory.getLogger(Subscriptions.class);

    private final JdbcClient jdbc;
    private final Razorpay razorpay;
    private final BillingSettings settings;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    public Subscriptions(JdbcClient jdbc, Razorpay razorpay, BillingSettings settings,
            PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.razorpay = razorpay;
        this.settings = settings;
        this.tx = new TransactionTemplate(transactions);
    }

    /** What checkout needs: {@code startsAt} null when the first charge is now. */
    public record Checkout(String keyId, String subscriptionId, Instant startsAt) {
    }

    /** What the account page shows. */
    public record State(boolean pro, Instant renewsOn, Instant endsOn, boolean paymentFailed, String fixUrl,
            boolean waiting, boolean canSubscribe, boolean canCancel) {
    }

    private record Row(String id, String status, int paidCount, Instant paidUntil, Instant chargeAt, Instant startsAt,
            boolean cancelAtEnd, String shortUrl) {

        boolean over() {
            return OVER.contains(status);
        }

        boolean running() {
            return !cancelAtEnd && RUNNING.contains(status);
        }
    }

    public boolean isPro(long account) {
        return jdbc.sql(PRO).param(account).query(Boolean.class).single();
    }

    public State state(long account) {
        List<Row> rows = rows(account);
        boolean pro = isPro(account);
        Row renewing = rows.stream().filter(r -> r.running() && !r.status().equals("pending")).findFirst().orElse(null);
        Row failed = rows.stream()
                .filter(r -> !r.cancelAtEnd() && (r.status().equals("pending") || r.status().equals("halted")))
                .findFirst().filter(r -> renewing == null).orElse(null);
        Instant renewsOn = renewing == null ? null
                : renewing.paidCount() > 0 ? renewing.chargeAt() : renewing.startsAt();
        Instant endsOn = !pro || rows.stream().anyMatch(Row::running) ? null
                : rows.stream().map(Row::paidUntil).filter(java.util.Objects::nonNull)
                        .max(Comparator.naturalOrder()).orElse(null);
        return new State(pro, renewsOn, endsOn, failed != null, failed == null ? null : failed.shortUrl(),
                !pro && renewing != null,
                settings.on() && rows.stream().noneMatch(Row::running),
                settings.on() && rows.stream().anyMatch(r -> !r.cancelAtEnd() && !r.over()
                        && !r.status().equals("created")));
    }

    /** Upgrade: a subscription for checkout to open. An unused one from a checkout that was closed is offered again. */
    public Checkout start(long account) {
        requireOn();
        return tx.execute(status -> {
            lock(account);
            rows(account).stream().filter(r -> !r.over()).forEach(r -> refresh(r.id()));
            List<Row> rows = rows(account);
            if (rows.stream().anyMatch(Row::running)) {
                throw new ConflictException("You already have a Pro subscription. If a payment failed, fix it from "
                        + "your account page.");
            }
            // one Razorpay gave up on would ask to be paid again beside the new one
            rows.stream().filter(r -> r.status().equals("halted") && !r.cancelAtEnd()).forEach(r -> cancelNow(r.id()));
            // time already paid for is used up first
            Instant paidUntil = rows.stream().map(Row::paidUntil).filter(java.util.Objects::nonNull)
                    .max(Comparator.naturalOrder()).filter(at -> at.isAfter(Instant.now().plusSeconds(900))).orElse(null);
            for (Row row : rows.stream().filter(r -> r.status().equals("created") && !r.cancelAtEnd()).toList()) {
                if (java.util.Objects.equals(row.startsAt(), paidUntil)) {
                    return new Checkout(settings.keyId(), row.id(), paidUntil);
                }
                cancelUnused(row.id()); // its first charge would be on the wrong day
            }
            razorpay.requirePlanMatchesPrice();
            Razorpay.Subscription made = razorpay.create(account, paidUntil);
            jdbc.sql("""
                    insert into cloud.subscription(id, account_id, status, starts_at, short_url)
                    values (?, ?, ?, ?, ?)""")
                    .params(made.id(), account, made.status(), utc(paidUntil), made.shortUrl()).update();
            return new Checkout(settings.keyId(), made.id(), paidUntil);
        });
    }

    /** The browser says a payment went through: checked, then Razorpay is asked. */
    public void confirm(long account, String paymentId, String subscriptionId, String signature) {
        requireOn();
        if (rows(account).stream().noneMatch(r -> r.id().equals(subscriptionId))) {
            throw new NotFoundException("That subscription isn't on this account.");
        }
        if (paymentId == null || !razorpay.paymentSigned(paymentId, subscriptionId, signature)) {
            throw new BadRequestException("That payment didn't check out. You have not been upgraded.");
        }
        refresh(subscriptionId);
    }

    /**
     * No further charge. A period that is paid for runs to its end; anything else (not paid yet, or a renewal that
     * is failing) ends at once.
     */
    public void cancel(long account) {
        requireOn();
        tx.executeWithoutResult(status -> {
            lock(account);
            rows(account).stream().filter(r -> !r.over() && !r.cancelAtEnd()).forEach(r -> refresh(r.id()));
            List<Row> open = rows(account).stream().filter(r -> !r.over() && !r.cancelAtEnd()).toList();
            if (open.stream().allMatch(r -> r.status().equals("created"))) {
                throw new ConflictException("There is no subscription to cancel.");
            }
            for (Row row : open) {
                if (row.status().equals("active") && row.paidCount() > 0) {
                    razorpay.cancel(row.id(), true);
                    jdbc.sql("update cloud.subscription set cancel_at_end = true, updated_at = now() where id = ?")
                            .param(row.id()).update();
                } else if (row.status().equals("created")) {
                    cancelUnused(row.id()); // must not undo the record of the cancellation that matters
                } else {
                    cancelNow(row.id());
                }
            }
        });
    }

    /**
     * Runs {@code delete} once nothing of this account can be charged any more, under the same lock, so no checkout
     * slips in between. A subscription that can't be cancelled keeps the account.
     */
    public void cancelForDeletion(long account, Runnable delete) {
        tx.executeWithoutResult(status -> {
            lock(account);
            try {
                rows(account).stream().filter(r -> !r.over()).forEach(r -> stopForGood(r.id()));
            } catch (BadGatewayException | NotFoundException e) {
                throw new BadGatewayException("Your subscription could not be cancelled with Razorpay, so your account "
                        + "was not deleted. Try again in a few minutes.");
            }
            delete.run();
        });
    }

    private void stopForGood(String id) {
        requireOn();
        refresh(id);
        Row row = row(id);
        if (row.over()) {
            return;
        }
        try {
            cancelNow(id);
        } catch (BadGatewayException e) {
            if (!row.cancelAtEnd()) {
                throw e;
            }
            // already set to end with its period: it won't be charged again
        }
    }

    /**
     * A webhook, its body as it arrived. Anything about a subscription of ours makes us ask Razorpay; when that fails
     * the failure is passed on, so Razorpay sends the notice again.
     */
    public void notice(byte[] body, String signature, String eventId) {
        requireOn();
        if (!razorpay.webhookSigned(body, signature)) {
            throw new BadRequestException("The signature doesn't match.");
        }
        String subscription;
        try {
            subscription = json.readTree(body).path("payload").path("subscription").path("entity").path("id")
                    .asString("");
        } catch (JacksonException e) {
            throw new BadRequestException("The notice is not JSON.");
        }
        boolean seen = eventId != null && jdbc.sql("select count(*) from cloud.razorpay_event where id = ?")
                .param(eventId).query(Long.class).single() > 0;
        if (seen || subscription.isEmpty()) {
            return;
        }
        refresh(subscription);
        if (eventId != null) {
            jdbc.sql("insert into cloud.razorpay_event(id) values (?) on conflict do nothing").param(eventId).update();
        }
    }

    /** Hourly: asks about every subscription that can still change, in case a notice never came. */
    public void reconcile() {
        if (!settings.on()) {
            return;
        }
        jdbc.sql("delete from cloud.razorpay_event where received_at < now() - interval '30 days'").update();
        // a checkout nobody finished is given up on after two days
        List<String> open = jdbc.sql("""
                select id from cloud.subscription where status not in ('cancelled', 'completed', 'expired')
                and (status <> 'created' or created_at > now() - interval '2 days') order by updated_at""")
                .query(String.class).list();
        for (String id : open) {
            try {
                refresh(id);
            } catch (RuntimeException e) {
                log.warn("Could not refresh subscription {}", id, e);
            }
        }
    }

    /** Every payment of the account, newest first, as Razorpay has them. */
    public List<Razorpay.Payment> payments(long account) {
        if (!settings.on()) {
            return List.of();
        }
        return rows(account).stream().filter(r -> r.paidCount() > 0)
                .flatMap(r -> razorpay.payments(r.id()).stream())
                .sorted(Comparator.comparing(Razorpay.Payment::paidAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /**
     * Stores what Razorpay says now. The row stays locked while asking, so an older answer can't be written after a
     * newer one. Paid time only moves on when another payment has been counted. Unknown ids are ignored.
     */
    private void refresh(String id) {
        tx.executeWithoutResult(status -> {
            if (jdbc.sql("select id from cloud.subscription where id = ? for update").param(id).query(String.class)
                    .optional().isEmpty()) {
                return;
            }
            Razorpay.Subscription now = razorpay.fetch(id);
            // a count without its period's end is left for the next look
            int counted = now.currentEnd() == null ? 0 : now.paidCount();
            jdbc.sql("""
                    update cloud.subscription set status = :status,
                        paid_until = case when :counted > paid_count then greatest(paid_until, :end) else paid_until end,
                        paid_count = greatest(paid_count, :counted), charge_at = :charge,
                        short_url = coalesce(:url, short_url), updated_at = now()
                    where id = :id""")
                    .param("status", now.status()).param("counted", counted)
                    .param("end", utc(now.currentEnd()), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                    .param("charge", utc(now.chargeAt()), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                    .param("url", now.shortUrl(), java.sql.Types.VARCHAR).param("id", id).update();
        });
    }

    private void cancelNow(String id) {
        razorpay.cancel(id, false);
        jdbc.sql("update cloud.subscription set cancel_at_end = true, status = 'cancelled' where id = ?").param(id)
                .update();
    }

    /** A checkout nobody finished: cancelled if Razorpay will, else left for another time. */
    private void cancelUnused(String id) {
        try {
            cancelNow(id);
        } catch (BadGatewayException e) {
            log.warn("Could not cancel the unused subscription {}", id);
        }
    }

    /** One checkout, cancellation or deletion of an account at a time. */
    private void lock(long account) {
        jdbc.sql("select id from cloud.account where id = ? for no key update").param(account).query(Long.class)
                .single();
    }

    private Row row(String id) {
        return jdbc.sql("select * from cloud.subscription where id = ?").param(id).query(Subscriptions::row).single();
    }

    private List<Row> rows(long account) {
        return jdbc.sql("select * from cloud.subscription where account_id = ? order by created_at desc")
                .param(account).query(Subscriptions::row).list();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getString("id"), rs.getString("status"), rs.getInt("paid_count"), instant(rs, "paid_until"),
                instant(rs, "charge_at"), instant(rs, "starts_at"), rs.getBoolean("cancel_at_end"),
                rs.getString("short_url"));
    }

    private void requireOn() {
        if (!settings.on()) {
            throw new NotFoundException("Billing isn't switched on.");
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
