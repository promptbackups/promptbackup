package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.kvn.promptstore.Editions;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.sync.SyncService;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PBACKUP-42: a failed renewal warns, keeps Pro while Razorpay retries, and never costs a chat. */
class FailedPaymentTest extends CloudBillingSupport {

    @Autowired
    PostgreSQLContainer postgres;

    private Person failing() {
        Person me = pro();
        fill(me);
        String subscription = subscriptionOf(me);
        jdbc.sql("update cloud.subscription set paid_until = now() - interval '1 minute' where account_id = ?")
                .param(me.id()).update();
        RAZORPAY.fail(subscription);
        assertThat(webhook("subscription.pending", subscription).statusCode()).isEqualTo(200);
        return me;
    }

    @Test
    void theAccountPageSaysItFailedAndLinksTheFixWhileProCarriesOn() {
        Person me = failing();

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(this.<Boolean>account(me, "$.paymentFailed")).isTrue();
        assertThat(this.<String>account(me, "$.fixUrl")).isEqualTo("https://rzp.io/i/" + subscriptionOf(me));
        assertThat(save(me, "while retrying").statusCode()).isEqualTo(201);
    }

    @Test
    void aRetryThatSucceedsClearsTheWarning() {
        Person me = failing();
        String subscription = subscriptionOf(me);

        RAZORPAY.charge(subscription);
        webhook("subscription.charged", subscription);

        assertThat(this.<Boolean>account(me, "$.paymentFailed")).isFalse();
        assertThat(this.<String>account(me, "$.renewsOn")).isNotNull();
    }

    @Test
    void whenRazorpayGivesUpItIsFreeAndNothingIsDeleted() {
        Person me = failing();
        save(me, "fourth");
        String subscription = subscriptionOf(me);

        RAZORPAY.halt(subscription);
        webhook("subscription.halted", subscription);

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        assertThat(this.<Boolean>account(me, "$.paymentFailed")).isTrue();
        assertThat(api(me, "GET", "/api/prompts", null).body()).contains("\"totalElements\":4");
        assertThat(browser(me, "GET", "/api/account/export", null).statusCode()).isEqualTo(200);
        assertThat(save(me, "fifth").statusCode()).isEqualTo(402);
        // subscribing anew cancels the one given up on, so it can't ask to be paid again
        assertThat(checkout(me)).isNotEqualTo(subscription);
        assertThat(RAZORPAY.subs.get(subscription).status).isEqualTo("cancelled");
    }

    @Test
    void theDesktopSyncStatusSaysSoToo() throws Exception {
        Person me = failing();
        String name = "desk_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var s = c.createStatement()) {
            s.execute("create database " + name);
        }
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1"),
                postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).locations(Editions.desktop()).load().migrate();
        SyncService sync = new SyncService(JdbcClient.create(ds), mock(RestartLoop.class));
        String url = "http://127.0.0.1:" + port;
        sync.configure(true, url, me.token());

        sync.syncNow();

        assertThat(sync.status().fixPaymentUrl()).isEqualTo(url + "/profile.html");
        String subscription = subscriptionOf(me);
        RAZORPAY.charge(subscription);
        webhook("subscription.charged", subscription);
        sync.syncNow();
        assertThat(sync.status().fixPaymentUrl()).isNull();
    }
}
