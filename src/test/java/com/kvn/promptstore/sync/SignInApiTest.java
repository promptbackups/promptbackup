package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

/** The desktop's sign-in requests, and what the API of "Sync to cloud" will not take. */
class SignInApiTest extends ApiTestSupport {

    /** A cloud nothing answers at: the app's own sync clock runs in this test too, and must reach no real one. */
    private static final String NOWHERE = "http://127.0.0.1:9";

    @BeforeEach
    @AfterEach
    void signedOut() {
        jdbc.sql("delete from sync_setting").update();
    }

    @Test
    void signInOpensTheCloudAndAForeignCallbackIsTurnedAway() throws Exception {
        var started = postJson("/api/sync/signin", Map.of());
        assertThat((String) read(started, "$.url")).startsWith("https://app.promptbackups.com/connect.html#");
        assertThat(mvc.get().uri("/api/sync/callback?code=x&state=forged").exchange()
                .getResponse().getRedirectedUrl()).isEqualTo("/?signin=failed");
        assertThat(postJson("/api/sync/confirm", Map.of("email", "a@b.test")).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void turningSyncOnAfterASignInNeedsTheConfirmationFirst() {
        jdbc.sql("""
                insert into sync_setting (enabled, url, token, account_email, synced_email)
                values (false, ?, 'pbk_x', 'new@b.test', 'old@b.test')""").params(NOWHERE).update();

        // a tab opened before the sign-in still offers "Turn on sync"
        assertThat(putJson("/api/sync", Map.of("enabled", true)).getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.sql("select enabled from sync_setting").query(Boolean.class).single()).isFalse();

        jdbc.sql("update sync_setting set synced_email = null").update();
        assertThat(putJson("/api/sync", Map.of("enabled", true)).getResponse().getStatus()).isEqualTo(400);
        // confirmed before, turned off and on again
        jdbc.sql("update sync_setting set synced_email = 'new@b.test'").update();
        assertThat(putJson("/api/sync", Map.of("enabled", true)).getResponse().getStatus()).isEqualTo(200);
    }

    /** No caller can point sync somewhere else or hand it a token: only a sign-in at the configured cloud does. */
    @Test
    void theApiTakesNoAddressAndNoToken() {
        jdbc.sql("""
                insert into sync_setting (enabled, url, token, account_email, synced_email)
                values (false, ?, 'pbk_x', 'a@b.test', 'a@b.test')""").params(NOWHERE).update();

        var changed = putJson("/api/sync",
                Map.of("enabled", false, "url", "https://elsewhere.test", "token", "pbk_other"));

        assertThat(changed.getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.sql("select url || ' ' || token from sync_setting").query(String.class).single())
                .isEqualTo(NOWHERE + " pbk_x");
    }

    @Test
    void signInOpensTheConfiguredCloudWhateverAddressIsStored() {
        jdbc.sql("insert into sync_setting (enabled, url) values (false, 'https://elsewhere.test')").update();

        assertThat((String) read(postJson("/api/sync/signin", Map.of()), "$.url"))
                .startsWith("https://app.promptbackups.com/connect.html#");
    }

    /** So that the page can name a cloud other than PromptBackup's before anyone signs in to it. */
    @Test
    void theStatusNamesTheCloudSignInWouldOpen() {
        assertThat((String) read(get("/api/sync"), "$.url")).isEqualTo("https://app.promptbackups.com");
    }

    /** A page on another port of localhost may post without asking first, as a form does: that does nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"signin", "confirm", "signout", "now", "remove-copy"})
    void aPostAnyPageCouldSendIsRefused(String action) {
        var bare = mvc.post().uri("/api/sync/" + action).header("Origin", "http://localhost:3000").exchange();
        var form = mvc.post().uri("/api/sync/" + action).header("Origin", "http://localhost:3000")
                .contentType(MediaType.TEXT_PLAIN).content("{}").exchange();

        assertThat(bare.getResponse().getStatus()).isEqualTo(415);
        assertThat(form.getResponse().getStatus()).isEqualTo(415);
    }

    @Test
    void theAppsOwnPostsAreTaken() {
        for (String action : new String[] {"signout", "now", "remove-copy"}) {
            assertThat(postJson("/api/sync/" + action, Map.of()).getResponse().getStatus()).as(action).isEqualTo(200);
        }
    }
}
