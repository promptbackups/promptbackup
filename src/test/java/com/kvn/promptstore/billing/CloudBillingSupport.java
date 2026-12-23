package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.kvn.promptstore.TestcontainersConfiguration;
import com.kvn.promptstore.cloud.AccountSchemas;
import com.kvn.promptstore.cloud.AccountStore;
import com.kvn.promptstore.cloud.SessionService;
import com.kvn.promptstore.cloud.TokenService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The cloud edition over real HTTP, billing on against {@link FakeRazorpay}; the free plan holds 3 chats. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
abstract class CloudBillingSupport {

    static final FakeRazorpay RAZORPAY = new FakeRazorpay();

    @DynamicPropertySource
    static void billing(DynamicPropertyRegistry registry) {
        registry.add("promptstore.billing.api", RAZORPAY::url);
        registry.add("promptstore.billing.key-id", () -> FakeRazorpay.KEY_ID);
        registry.add("promptstore.billing.key-secret", () -> FakeRazorpay.KEY_SECRET);
        registry.add("promptstore.billing.webhook-secret", () -> FakeRazorpay.WEBHOOK_SECRET);
        registry.add("promptstore.billing.plan-id", () -> FakeRazorpay.PLAN);
        registry.add("promptstore.billing.free-chats", () -> "3");
        registry.add("promptstore.cloud.invited", () -> IntStream.range(0, 200).mapToObj(i -> "u" + i + "@b.test")
                .collect(Collectors.joining(",")));
    }

    private static int people;

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    AccountSchemas schemas;
    @Autowired
    TokenService tokens;
    @Autowired
    SessionService sessions;
    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newHttpClient();

    /** A new signed-in person: their id, a browser session and an API token. */
    record Person(long id, String session, String token) {
    }

    @BeforeEach
    void razorpayIsUp() {
        RAZORPAY.down = false;
        RAZORPAY.planAmount = 49900;
    }

    Person person() {
        int n = people++;
        long id = accounts.signedIn("sub-" + n + "-" + UUID.randomUUID(), "u" + n + "@b.test").id();
        schemas.create(id);
        return new Person(id, sessions.start(id), tokens.issue(id, "test"));
    }

    HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    HttpRequest.Builder request(String method, String path, String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
    }

    /** As the person's AI tool or extension. */
    HttpResponse<String> api(Person who, String method, String path, String body) {
        return send(request(method, path, body).header("Authorization", "Bearer " + who.token()));
    }

    /** As the person's browser. */
    HttpResponse<String> browser(Person who, String method, String path, String body) {
        return send(request(method, path, body).header("Cookie", "__session=" + who.session()));
    }

    HttpResponse<String> save(Person who, String question) {
        return api(who, "POST", "/api/prompts",
                "{\"workspace\":\"w\",\"prompt\":\"" + question + "\",\"response\":\"answer\"}");
    }

    void fill(Person who) {
        for (int i = 1; i <= 3; i++) {
            assertThat(save(who, "question " + i).statusCode()).isEqualTo(201);
        }
    }

    <T> T account(Person who, String path) {
        var response = browser(who, "GET", "/api/account/billing", null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonPath.read(response.body(), path);
    }

    static <T> T json(HttpResponse<String> response, String path) {
        return JsonPath.read(response.body(), path);
    }
}
