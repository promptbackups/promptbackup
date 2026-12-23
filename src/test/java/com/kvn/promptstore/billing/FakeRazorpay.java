package com.kvn.promptstore.billing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/** The parts of Razorpay's Subscriptions API the cloud uses, in memory. */
final class FakeRazorpay {

    static final String KEY_ID = "rzp_test_fake";
    static final String KEY_SECRET = "fake-key-secret";
    static final String WEBHOOK_SECRET = "fake-webhook-secret";
    static final String PLAN = "plan_fake";

    static final class Sub {
        String id;
        String status = "created";
        int paid;
        Long currentEnd;
        Long chargeAt;
        Long startAt;
        String account;
        final List<Map<String, Object>> invoices = new ArrayList<>();
    }

    final Map<String, Sub> subs = new ConcurrentHashMap<>();
    /** What was asked of it, as "METHOD path body". */
    final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
    volatile boolean down;
    volatile int planAmount = 49900;
    private final AtomicInteger ids = new AtomicInteger();
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;

    FakeRazorpay() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    /** A successful charge: the first one or a renewal or a retry. */
    void charge(String id) {
        Sub sub = subs.get(id);
        sub.status = "active";
        sub.paid++;
        sub.currentEnd = Instant.now().plusSeconds(30L * 86400).getEpochSecond();
        sub.chargeAt = sub.currentEnd;
        sub.invoices.add(Map.of("id", "inv_" + ids.incrementAndGet(), "status", "paid", "amount", planAmount,
                "paid_at", Instant.now().getEpochSecond(), "short_url", "https://rzp.io/i/receipt" + sub.paid));
    }

    /** A renewal that failed: a new period starts unpaid while Razorpay retries. */
    void fail(String id) {
        Sub sub = subs.get(id);
        sub.status = "pending";
        sub.currentEnd = Instant.now().plusSeconds(60L * 86400).getEpochSecond();
    }

    void halt(String id) {
        subs.get(id).status = "halted";
    }

    static String sign(String text, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(exchange.getRequestMethod() + " " + path + " " + body);
        String auth = "Basic " + Base64.getEncoder()
                .encodeToString((KEY_ID + ":" + KEY_SECRET).getBytes(StandardCharsets.UTF_8));
        if (!auth.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            answer(exchange, 401, error("Authentication failed"));
        } else if (down) {
            answer(exchange, 500, error("Down"));
        } else if (path.equals("/v1/plans/" + PLAN)) {
            answer(exchange, 200, Map.of("id", PLAN, "period", "monthly", "interval", 1,
                    "item", Map.of("amount", planAmount, "currency", "INR")));
        } else if (path.equals("/v1/subscriptions")) {
            var asked = json.readTree(body);
            Sub sub = new Sub();
            sub.id = "sub_" + ids.incrementAndGet() + "_" + System.nanoTime();
            sub.account = asked.path("notes").path("account").asString(null);
            sub.startAt = asked.has("start_at") ? asked.path("start_at").asLong() : null;
            subs.put(sub.id, sub);
            answer(exchange, 200, view(sub));
        } else if (path.equals("/v1/invoices")) {
            Sub sub = subs.get(exchange.getRequestURI().getQuery().replace("subscription_id=", ""));
            answer(exchange, 200, Map.of("items", sub == null ? List.of() : sub.invoices));
        } else {
            String[] parts = path.split("/");
            Sub sub = parts.length > 3 ? subs.get(parts[3]) : null;
            if (sub == null) {
                answer(exchange, 400, error("The id provided does not exist"));
            } else if (parts.length == 4) {
                answer(exchange, 200, view(sub));
            } else if (sub.status.equals("cancelled")) {
                answer(exchange, 400, error("Subscription is not cancellable in cancelled status."));
            } else {
                if (!json.readTree(body).path("cancel_at_cycle_end").asBoolean()) {
                    sub.status = "cancelled";
                }
                answer(exchange, 200, view(sub));
            }
        }
    }

    private static Map<String, Object> error(String why) {
        return Map.of("error", Map.of("code", "BAD_REQUEST_ERROR", "description", why));
    }

    private static Map<String, Object> view(Sub sub) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", sub.id);
        view.put("status", sub.status);
        view.put("paid_count", sub.paid);
        view.put("current_end", sub.currentEnd);
        view.put("charge_at", sub.chargeAt);
        view.put("start_at", sub.startAt);
        view.put("short_url", "https://rzp.io/i/" + sub.id);
        return view;
    }

    private void answer(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
