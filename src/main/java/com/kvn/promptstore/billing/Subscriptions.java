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
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each account's subscriptions. What is stored here only ever comes from asking Razorpay: a payment in the browser or a
 * webhook merely says when to ask, so late, repeated and out-of-order news can't leave a wrong plan behind. No
 * transaction or row lock is held while asking: a person's own requests take turns by a lease on their account, and
 * answers are put in order by the number each question took before it was asked.
 */
public class Subscriptions {

    /**
     * Pro: paid time that hasn't run out (not once Razorpay gave up), a paid subscription that is charging or still
     * retrying, or one taken out again while paid time was left: it waits for that to run out, and its first charge
     * has a few days of retries like any renewal.
     */
    private static final String PRO = """
            select exists (select 1 from cloud.subscription where account_id = ? and (
                   status <> 'halted' and paid_until > now()
                or not cancel_at_end and status in ('active', 'pending') and paid_count > 0
                or not cancel_at_end and status in ('authenticated', 'pending')
                   and starts_at + interval '5 days' > now()))""";

    /** Never charges again. */
    private static final Set<String> OVER = Set.of("cancelled", "completed", "expired");
    /** Agreed to and will charge: a second one must not be started beside it. */
    private static final Set<String> RUNNING = Set.of("authenticated", "active", "pending", "paused");

    private static final Logger log = LoggerFactory.getLogger(Subscriptions.class);

    private final JdbcClient jdbc;
    private final Razorpay razorpay;
    private final BillingSettings settings;
    private final JsonMapper json = JsonMapper.builder().build();

    public Subscriptions(JdbcClient jdbc, Razorpay razorpay, BillingSettings settings) {
        this.jdbc = jdbc;
        this.razorpay = razorpay;
        this.settings = settings;
    }

    /** What checkout needs: {@code startsAt} null when the first charge is now. */
    public record Checkout(String keyId, String subscriptionId, Instant startsAt) {
    }

    /** What the account page shows; {@code period} null for someone who isn't subscribed. */
    public record State(boolean pro, Instant renewsOn, Instant endsOn, boolean paymentFailed, String fixUrl,
            boolean waiting, boolean canSubscribe, boolean canCancel, String period) {
    }

    private record Row(String id, String status, int paidCount, Instant paidUntil, Instant chargeAt, Instant startsAt,
            boolean cancelAtEnd, String shortUrl, Instant createdAt, String period) {

        boolean over() {
            return OVER.contains(status);
        }

        boolean running() {
            return !cancelAtEnd && RUNNING.contains(status);
        }

        /** Agreed to, not over and not set to end; a checkout nobody finished ("created") never charges. */
        boolean mayCharge() {
            return !cancelAtEnd && !over() && !status.equals("created");
        }
    }

    public boolean isPro(long account) {
        return jdbc.sql(PRO).param(account).query(Boolean.class).single();
    }

    /** Whether a subscription of this account may still charge. Answered from what is stored: no keys needed. */
    public boolean mayStillCharge(long account) {
        return rows(account).stream().anyMatch(Row::mayCharge);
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
        // the one that charges next, else the one whose paid time is running out
        String period = rows.stream().filter(Row::mayCharge).findFirst()
                .or(() -> rows.stream().filter(r -> pro && r.paidUntil() != null)
                        .max(Comparator.comparing(Row::paidUntil)))
                .map(Row::period).orElse(null);
        return new State(pro, renewsOn, endsOn, failed != null, failed == null ? null : failed.shortUrl(),
                !pro && renewing != null,
                settings.on() && rows.stream().noneMatch(Row::running),
                settings.reachable() && rows.stream().anyMatch(Row::mayCharge), period);
    }

    /** Upgrade: a subscription for checkout to open. An unused one from a checkout that was closed is offered again. */
    public Checkout start(long account, Period period) {
        requireOn();
        if (period == Period.YEARLY && !settings.yearlyOn()) {
            throw new BadRequestException("Paying by the year isn't available. Choose monthly.");
        }
        return inTurn(account, () -> {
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
            // offered again only while there is still time to pay it
            Instant fresh = Instant.now().minus(Razorpay.CHECKOUT_OPEN.minusHours(1));
            for (Row row : rows.stream().filter(r -> r.status().equals("created") && !r.cancelAtEnd()).toList()) {
                if (row.period().equals(period.word()) && java.util.Objects.equals(row.startsAt(), paidUntil)
                        && row.createdAt().isAfter(fresh)) {
                    return new Checkout(settings.keyId(), row.id(), paidUntil);
                }
                cancelUnused(row.id()); // the other period, wrong day for its first charge, or about to expire
            }
            razorpay.requirePlanMatchesPrice(period);
            Razorpay.Subscription made = razorpay.create(account, paidUntil, period);
            jdbc.sql("""
                    insert into cloud.subscription(id, account_id, status, starts_at, short_url, period)
                    values (?, ?, ?, ?, ?, ?)""")
                    .params(made.id(), account, made.status(), utc(paidUntil), made.shortUrl(), period.word())
                    .update();
            return new Checkout(settings.keyId(), made.id(), paidUntil);
        });
    }

    /**
     * The browser says a payment went through: Razorpay is asked, and only its answer counts. The signature decides
     * nothing: an account may hold several key secrets, and checkout may sign with another one than ours.
     */
    public void confirm(long account, String paymentId, String subscriptionId, String signature) {
        requireReachable();
        if (rows(account).stream().noneMatch(r -> r.id().equals(subscriptionId))) {
            throw new NotFoundException("That subscription isn't on this account.");
        }
        if (paymentId == null || !razorpay.paymentSigned(paymentId, subscriptionId, signature)) {
            log.warn("The checkout signature of {} is not from our key secret; Razorpay is asked", subscriptionId);
        }
        inTurn(account, () -> {
            refresh(subscriptionId);
            return null;
        });
    }

    /**
     * No further charge. A period that is paid for runs to its end; anything else (not paid yet, or a renewal that
     * is failing) ends at once. Each one's outcome is kept as it happens.
     */
    public void cancel(long account) {
        requireReachable();
        inTurn(account, () -> {
            rows(account).stream().filter(r -> !r.over() && !r.cancelAtEnd()).forEach(r -> refresh(r.id()));
            List<Row> open = rows(account).stream().filter(r -> !r.over() && !r.cancelAtEnd()).toList();
            if (open.stream().allMatch(r -> r.status().equals("created"))) {
                throw new ConflictException("There is no subscription to cancel.");
            }
            for (Row row : open) {
                if (row.status().equals("active") && row.paidCount() > 0) {
                    cancelAtCycleEnd(row.id());
                } else if (row.status().equals("created")) {
                    cancelUnused(row.id()); // must not undo the record of the cancellation that matters
                } else {
                    cancelNow(row.id());
                }
            }
            return null;
        });
    }

    /**
     * Runs {@code delete} once nothing of this account can be charged any more, while no checkout can slip in between.
     * A subscription that can't be cancelled keeps the account.
     */
    public void cancelForDeletion(long account, Runnable delete) {
        inTurn(account, () -> {
            try {
                rows(account).stream().filter(r -> !r.over()).forEach(r -> stopForGood(r.id()));
            } catch (BadGatewayException | NotFoundException e) {
                throw new BadGatewayException("Your subscription could not be cancelled with Razorpay, so your account "
                        + "was not deleted. Try again in a few minutes.");
            }
            delete.run();
            return null;
        });
    }

    private void stopForGood(String id) {
        requireReachable();
        refresh(id);
        Row row = row(id);
        if (row.over()) {
            return;
        }
        try {
            cancelNow(id);
        } catch (BadGatewayException e) {
            // already set to end with its period: it won't be charged again
            boolean ending = row.cancelAtEnd();
            // never paid and Razorpay won't cancel it: nothing to charge, and it expires within a day
            boolean unused = row.status().equals("created") && e instanceof Razorpay.Refused;
            if (!ending && !unused) {
                throw e;
            }
        }
    }

    /**
     * A webhook, its body as it arrived. Anything about a subscription of ours makes us ask Razorpay; when that fails
     * the failure is passed on, so Razorpay sends the notice again.
     */
    public void notice(byte[] body, String signature, String eventId) {
        requireReachable();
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
        if (!settings.reachable()) {
            return;
        }
        jdbc.sql("delete from cloud.razorpay_event where received_at < now() - interval '30 days'").update();
        // unused checkouts too: Razorpay expires them, which takes them off this list
        List<String> open = jdbc.sql("""
                select id from cloud.subscription where status not in ('cancelled', 'completed', 'expired')
                order by updated_at""")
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
        if (!settings.reachable()) {
            return List.of();
        }
        // only reads, so it takes no turn: a page still loading must not get in the way of an Upgrade or a Cancel
        return rows(account).stream().filter(r -> r.paidCount() > 0)
                .flatMap(r -> razorpay.payments(r.id(), r.period()).stream())
                .sorted(Comparator.comparing(Razorpay.Payment::paidAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /**
     * Stores what Razorpay says now. The question takes its number first, so an answer to an earlier question never
     * overwrites a later one. Paid time only moves on when another payment has been counted. Unknown ids are ignored.
     */
    private void refresh(String id) {
        Optional<Long> ticket = jdbc.sql(
                "select nextval('cloud.razorpay_question') from cloud.subscription where id = ?")
                .param(id).query(Long.class).optional();
        if (ticket.isEmpty()) {
            return;
        }
        Razorpay.Subscription now = razorpay.fetch(id);
        // a count without its period's end is left for the next look
        int counted = now.currentEnd() == null ? 0 : now.paidCount();
        jdbc.sql("""
                update cloud.subscription set status = :status,
                    paid_until = case when :counted > paid_count then greatest(paid_until, :end) else paid_until end,
                    paid_count = greatest(paid_count, :counted), charge_at = :charge,
                    short_url = coalesce(:url, short_url), question = :ticket, updated_at = now()
                where id = :id and question < :ticket""")
                .param("status", now.status()).param("counted", counted)
                .param("end", utc(now.currentEnd()), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("charge", utc(now.chargeAt()), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("url", now.shortUrl(), java.sql.Types.VARCHAR).param("ticket", ticket.get()).param("id", id)
                .update();
    }

    private void cancelNow(String id) {
        razorpay.cancel(id, false);
        jdbc.sql("""
                update cloud.subscription set cancel_at_end = true, status = 'cancelled',
                    question = nextval('cloud.razorpay_question'), updated_at = now() where id = ?""")
                .param(id).update();
    }

    /**
     * When the call fails Razorpay may have taken it all the same: it is asked, and a cancelled or scheduled
     * subscription is recorded as such.
     */
    private void cancelAtCycleEnd(String id) {
        try {
            razorpay.cancel(id, true);
        } catch (BadGatewayException e) {
            Razorpay.Subscription now = razorpay.fetch(id);
            if (!OVER.contains(now.status()) && !now.scheduledChange()) {
                throw e;
            }
        }
        jdbc.sql("update cloud.subscription set cancel_at_end = true, updated_at = now() where id = ?").param(id)
                .update();
    }

    /** A checkout nobody finished: cancelled if Razorpay will, else left to expire. */
    private void cancelUnused(String id) {
        try {
            cancelNow(id);
        } catch (BadGatewayException e) {
            log.warn("Could not cancel the unused subscription {}", id);
        }
    }

    /**
     * One billing request of an account at a time. A lease rather than a lock, so nothing is held in the database
     * while Razorpay is asked; it runs out by itself if this server stops half way.
     */
    private <T> T inTurn(long account, java.util.function.Supplier<T> work) {
        if (jdbc.sql("""
                update cloud.account set billing_busy_until = now() + interval '5 minutes'
                where id = ? and (billing_busy_until is null or billing_busy_until < now())""")
                .param(account).update() == 0) {
            throw new ConflictException("Another billing request for this account is still running. "
                    + "Try again in a moment.");
        }
        try {
            return work.get();
        } finally {
            jdbc.sql("update cloud.account set billing_busy_until = null where id = ?").param(account).update();
        }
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
                rs.getString("short_url"), instant(rs, "created_at"), rs.getString("period"));
    }

    private void requireOn() {
        if (!settings.on()) {
            throw new NotFoundException("Billing isn't switched on.");
        }
    }

    private void requireReachable() {
        if (!settings.reachable()) {
            throw new NotFoundException("Billing isn't set up on this server.");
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
