package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The desktop's sign-in requests. */
class SignInApiTest extends ApiTestSupport {

    @Test
    void signInOpensTheCloudAndAForeignCallbackIsTurnedAway() throws Exception {
        jdbc.sql("delete from sync_setting").update();

        var started = postJson("/api/sync/signin", Map.of());
        assertThat((String) read(started, "$.url")).startsWith("https://app.promptbackups.com/connect.html#");
        assertThat(mvc.get().uri("/api/sync/callback?code=x&state=forged").exchange()
                .getResponse().getRedirectedUrl()).isEqualTo("/?signin=failed");
        assertThat(postJson("/api/sync/confirm", Map.of("email", "a@b.test")).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void turningSyncOnAfterASignInNeedsTheConfirmationFirst() {
        jdbc.sql("delete from sync_setting").update();
        jdbc.sql("""
                insert into sync_setting (enabled, url, token, account_email, synced_email)
                values (false, 'https://app.promptbackups.com', 'pbk_x', 'new@b.test', 'old@b.test')""").update();

        // a tab opened before the sign-in still offers "Turn on sync"
        assertThat(mvc.put().uri("/api/sync").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}").exchange().getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.sql("select enabled from sync_setting").query(Boolean.class).single()).isFalse();

        jdbc.sql("update sync_setting set synced_email = null").update();
        assertThat(mvc.put().uri("/api/sync").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}").exchange().getResponse().getStatus()).isEqualTo(400);
        // confirmed before, turned off and on again
        jdbc.sql("update sync_setting set synced_email = 'new@b.test'").update();
        assertThat(mvc.put().uri("/api/sync").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}").exchange().getResponse().getStatus()).isEqualTo(200);
        jdbc.sql("delete from sync_setting").update();
    }
}
