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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "promptstore.billing.key-id=" + FakeRazorpay.KEY_ID, "promptstore.billing.key-secret=" + FakeRazorpay.KEY_SECRET,
        "promptstore.billing.webhook-secret=" + FakeRazorpay.WEBHOOK_SECRET,
        "promptstore.billing.plan-id=" + FakeRazorpay.PLAN, "promptstore.billing.free-chats=3"})
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
abstract class CloudBillingSupport {

    static final FakeRazorpay RAZORPAY = new FakeRazorpay();

    @DynamicPropertySource
    static void billing(DynamicPropertyRegistry registry) {
        registry.add("promptstore.billing.api", RAZORPAY::url);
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
    @Autowired
    Subscriptions subscriptions;

    final HttpClient http = HttpClient.newHttpClient();

    /** A new signed-in person: their id, a browser session and an API token. */
    record Person(long id, String session, String token) {
    }

    @BeforeEach
    void razorpayIsUp() {
        RAZORPAY.refuseCancel = false;
        RAZORPAY.failCancel = false;
        RAZORPAY.takeThenFail = false;
        RAZORPAY.hold = null;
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

    /** Upgrade pressed: the id of the subscription the checkout would open. */
    String checkout(Person who) {
        var response = browser(who, "POST", "/api/account/billing/checkout", "{}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response, "$.subscriptionId");
    }

    /** What Razorpay's checkout hands the page after a payment, sent to our server. */
    HttpResponse<String> confirm(Person who, String subscription, String secret) {
        String signature = FakeRazorpay.sign("pay_1|" + subscription, secret);
        return browser(who, "POST", "/api/account/billing/confirm", "{\"paymentId\":\"pay_1\",\"subscriptionId\":\""
                + subscription + "\",\"signature\":\"" + signature + "\"}");
    }

    static String notice(String event, String subscription) {
        return "{ \"event\" : \"" + event + "\",\"payload\":{\"subscription\":{\"entity\":{\"id\":\"" + subscription
                + "\",  \"status\":\"whatever\"}}},\"note\":\"ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8\"}";
    }

    HttpResponse<String> webhook(String body, String secret, String eventId) {
        return send(request("POST", "/internal/razorpay", body)
                .header("X-Razorpay-Signature", FakeRazorpay.sign(body, secret)).header("x-razorpay-event-id", eventId));
    }

    HttpResponse<String> webhook(String event, String subscription) {
        return webhook(notice(event, subscription), FakeRazorpay.WEBHOOK_SECRET, "evt_" + UUID.randomUUID());
    }

    /** A person who has paid for Pro. */
    Person pro() {
        Person me = person();
        String subscription = checkout(me);
        RAZORPAY.charge(subscription);
        assertThat(confirm(me, subscription, FakeRazorpay.KEY_SECRET).statusCode()).isEqualTo(200);
        return me;
    }

    /** A paying account from before, made without this server's checkout. */
    Person subscriber() {
        Person me = person();
        FakeRazorpay.Sub sub = RAZORPAY.given();
        RAZORPAY.charge(sub.id);
        jdbc.sql("""
                insert into cloud.subscription(id, account_id, status, paid_count, paid_until)
                values (?, ?, 'active', 1, now() + interval '30 days')""").params(sub.id, me.id()).update();
        return me;
    }

    String subscriptionOf(Person who) {
        return jdbc.sql("select id from cloud.subscription where account_id = ? order by created_at desc limit 1")
                .param(who.id()).query(String.class).single();
    }

    static <T> T json(HttpResponse<String> response, String path) {
        return JsonPath.read(response.body(), path);
    }
}
