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
    static final String LIVE_KEY_ID = "rzp_live_fake";
    static final String KEY_SECRET = "fake-key-secret";
    static final String WEBHOOK_SECRET = "fake-webhook-secret";
    static final String PLAN = "plan_fake";
    static final String YEARLY_PLAN = "plan_fake_yearly";

    static final class Sub {
        String id;
        String status = "created";
        int paid;
        Long currentEnd;
        Long chargeAt;
        Long startAt;
        Long expireBy;
        boolean scheduled;
        String account;
        String plan = PLAN;
        long cycles;
        final List<Map<String, Object>> invoices = new ArrayList<>();
    }

    final Map<String, Sub> subs = new ConcurrentHashMap<>();
    /** What was asked of it, as "METHOD path body". */
    final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
    volatile boolean down;
    /** Cancellations are turned down (400). */
    volatile boolean refuseCancel;
    /** Cancellations answer 500; a cycle-end one has been taken all the same when {@code takeThenFail}. */
    volatile boolean failCancel;
    volatile boolean takeThenFail;
    /** While set, every answer waits for it. */
    volatile java.util.concurrent.CountDownLatch hold;
    volatile int planAmount = 49900;
    volatile int yearlyAmount = 399900;
    /** What Razorpay says the yearly plan's period is. */
    volatile String yearlyPeriod = "yearly";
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
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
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
        boolean yearly = sub.plan.equals(YEARLY_PLAN);
        sub.currentEnd = Instant.now().plusSeconds((yearly ? 365L : 30L) * 86400).getEpochSecond();
        sub.chargeAt = sub.currentEnd;
        int number = ids.incrementAndGet();
        sub.invoices.add(Map.of("id", "inv_" + number, "payment_id", "pay_" + number, "status", "paid", "amount",
                yearly ? yearlyAmount : planAmount, "paid_at", Instant.now().getEpochSecond(),
                "billing_start", Instant.now().getEpochSecond(), "billing_end", sub.currentEnd,
                "short_url", "https://rzp.io/i/receipt" + sub.paid));
    }

    /** A renewal that failed: a new period starts unpaid while Razorpay retries. */
    void fail(String id) {
        Sub sub = subs.get(id);
        sub.status = "pending";
        sub.currentEnd = Instant.now().plusSeconds(60L * 86400).getEpochSecond();
    }

    /** A subscription made some other time, as if it were on the books already. */
    Sub given() {
        Sub sub = new Sub();
        sub.id = "sub_given_" + ids.incrementAndGet() + "_" + System.nanoTime();
        subs.put(sub.id, sub);
        return sub;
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
        var waitFor = hold;
        if (waitFor != null) {
            try {
                waitFor.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        String given = exchange.getRequestHeaders().getFirst("Authorization");
        if (!basic(KEY_ID).equals(given) && !basic(LIVE_KEY_ID).equals(given)) {
            answer(exchange, 401, error("Authentication failed"));
        } else if (down) {
            answer(exchange, 500, error("Down"));
        } else if (path.equals("/v1/plans/" + PLAN)) {
            answer(exchange, 200, Map.of("id", PLAN, "period", "monthly", "interval", 1,
                    "item", Map.of("amount", planAmount, "currency", "INR")));
        } else if (path.equals("/v1/plans/" + YEARLY_PLAN)) {
            answer(exchange, 200, Map.of("id", YEARLY_PLAN, "period", yearlyPeriod, "interval", 1,
                    "item", Map.of("amount", yearlyAmount, "currency", "INR")));
        } else if (path.equals("/v1/subscriptions")) {
            var asked = json.readTree(body);
            Sub sub = new Sub();
            sub.id = "sub_" + ids.incrementAndGet() + "_" + System.nanoTime();
            sub.plan = asked.path("plan_id").asString("");
            sub.cycles = asked.path("total_count").asLong();
            sub.account = asked.path("notes").path("account").asString(null);
            sub.startAt = asked.has("start_at") ? asked.path("start_at").asLong() : null;
            sub.expireBy = asked.has("expire_by") ? asked.path("expire_by").asLong() : null;
            subs.put(sub.id, sub);
            answer(exchange, 200, view(sub));
        } else if (path.equals("/v1/invoices")) {
            var query = new java.util.HashMap<String, String>();
            for (String pair : exchange.getRequestURI().getQuery().split("&")) {
                query.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
            }
            Sub sub = subs.get(query.get("subscription_id"));
            var all = sub == null ? List.<Map<String, Object>>of() : sub.invoices;
            // as Razorpay does: ten unless asked, never more than a hundred
            int count = Math.min(100, Integer.parseInt(query.getOrDefault("count", "10")));
            int skip = Math.min(all.size(), Integer.parseInt(query.getOrDefault("skip", "0")));
            answer(exchange, 200, Map.of("items", all.subList(skip, Math.min(all.size(), skip + count))));
        } else {
            String[] parts = path.split("/");
            Sub sub = parts.length > 3 ? subs.get(parts[3]) : null;
            if (sub == null) {
                answer(exchange, 400, error("The id provided does not exist"));
            } else if (parts.length == 4) {
                answer(exchange, 200, view(sub));
            } else if (refuseCancel) {
                answer(exchange, 400, error("The subscription cannot be cancelled."));
            } else if (failCancel) {
                sub.scheduled = takeThenFail;
                answer(exchange, 500, error("Down"));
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

    private static String basic(String keyId) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((keyId + ":" + KEY_SECRET).getBytes(StandardCharsets.UTF_8));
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
        view.put("has_scheduled_changes", sub.scheduled);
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
