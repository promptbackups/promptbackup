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
        assertThat(postJson("/api/sync/confirm", Map.of()).getResponse().getStatus()).isEqualTo(400);
    }
}
