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
    }

    @Test
    void everyCloudPageLinksToTheWebsite() throws Exception {
        for (String page : new String[] {"/signin.html", "/profile.html", "/connect.html", "/legal/pricing",
                "/legal/terms", "/legal/privacy", "/legal/refunds", "/legal/shipping", "/legal/contact", "/legal/about"}) {
            assertThat(get(page).body()).as(page)
                    .contains("<a href=\"https://promptbackups.com\">PromptBackup website</a>");
        }
    }

    @Test
    void theDailyBackupsAreDisclosed() throws Exception {
        assertThat(get("/legal/privacy.md").body()).contains("We back up the cloud database once a day",
                "keep the last seven backups", "backups for about a week").doesNotContain("no new backups");
        assertThat(get("/legal/terms.md").body()).contains("back up the cloud database once a day")
                .doesNotContain("no new backups");
    }

    @Test
    void thePagesRazorpayAsksForAreLinkedWhereASignedOutReviewerLands() throws Exception {
        assertThat(get("/signin.html").body()).contains("/legal/pricing", "/legal/terms", "/legal/privacy",
                "/legal/refunds", "/legal/shipping", "/legal/contact");
        // a checker that runs no script reads the text too
        assertThat(get("/legal/pricing").body()).contains("<title>Pricing · PromptBackup Cloud</title>", "Rs 499 a month");
        assertThat(get("/legal/refunds").body()).contains("Asking for a refund");
        // the prices on the page are the ones charged
        assertThat(get("/legal/pricing.md").body()).contains("Rs 499 a month", "Rs 3,999 a year");
        assertThat(get("/legal/refunds.md").body()).contains("within 7 days", "5 to 7 working days");
    }
}
