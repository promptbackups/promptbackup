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

/** The wording waits for the owner: until the setting is turned on, none of it is served or linked. */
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
    void nothingOfTheDraftsIsServedByDefault() throws Exception {
        for (String page : LegalController.PAGES) {
            assertThat(get("/legal/" + page).statusCode()).as(page).isEqualTo(404);
            assertThat(get("/legal/" + page + ".md").statusCode()).as(page).isEqualTo(404);
            assertThat(get("/legal/cloud-" + page + ".md").statusCode()).as(page).isEqualTo(404);
        }
        assertThat(get("/actuator/info").body()).contains("\"legal\":\"false\"");
    }
}
