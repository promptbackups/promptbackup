package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** Anyone, signed out, can read every page; nothing unfinished is among them. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class LegalPagesTest {

    @LocalServerPort
    int port;

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void everyPageAndItsTextAreThereSignedOut() throws Exception {
        for (String page : LegalController.PAGES) {
            var shell = get("/legal/" + page);
            assertThat(shell.statusCode()).as(page).isEqualTo(200);
            assertThat(shell.body()).contains("Content-Security-Policy", "/legal.js");
            var text = get("/legal/" + page + ".md");
            assertThat(text.statusCode()).as(page).isEqualTo(200);
            assertThat(text.body()).startsWith("# ").doesNotContain("OWNER", "DRAFT", "TODO");
        }
        assertThat(get("/legal/privacy.md").body()).contains("Razorpay", "Sync", "30 days", "Recently deleted");
        assertThat(get("/legal/nothing").statusCode()).isEqualTo(404);
        // still waiting for the owner
        for (String waiting : new String[] {"pricing", "refunds", "delivery", "cloud-pricing"}) {
            assertThat(get("/legal/" + waiting).statusCode()).as(waiting).isEqualTo(404);
            assertThat(get("/legal/" + waiting + ".md").statusCode()).as(waiting).isEqualTo(404);
        }
        assertThat(get("/signin.html").body()).contains("/legal/terms", "/legal/privacy");
    }
}
