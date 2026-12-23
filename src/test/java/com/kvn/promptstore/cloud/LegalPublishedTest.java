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

/** Turned on: anyone, signed out, can read every page. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "promptstore.legal.published=true")
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class LegalPublishedTest {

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
            assertThat(text.body()).startsWith("# ");
        }
        assertThat(get("/legal/privacy.md").body()).contains("Razorpay", "Sync", "180 days", "Recently deleted");
        assertThat(get("/legal/nothing").statusCode()).isEqualTo(404);
        assertThat(get("/actuator/info").body()).contains("\"legal\":\"true\"");
    }
}
