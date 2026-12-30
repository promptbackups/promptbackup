package com.kvn.promptstore.billing;

import com.kvn.promptstore.web.BadGatewayException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The parts of Razorpay's Subscriptions API this service uses, and its two signatures. Neither the keys nor what is
 * sent with them is ever logged.
 *
 * @see <a href="https://razorpay.com/docs/api/payments/subscriptions/">Subscriptions API</a>
 */
public class Razorpay {

    private static final Logger log = LoggerFactory.getLogger(Razorpay.class);
    private static final String UNREACHABLE = "Razorpay didn't answer as expected, so nothing was changed. "
            + "Try again in a minute.";

    /** A subscription as Razorpay has it now; the times may be null. */
    public record Subscription(String id, String status, int paidCount, Instant currentEnd, Instant chargeAt,
            String shortUrl, boolean scheduledChange) {
    }

    /** Razorpay understood and said no (a 4xx), unlike not answering. */
    static final class Refused extends BadGatewayException {
        private static final long serialVersionUID = 1L;

        Refused() {
            super(UNREACHABLE);
        }
    }

    /** How long a checkout can be finished; after that Razorpay expires the subscription. */
    static final Duration CHECKOUT_OPEN = Duration.ofHours(24);
    private static final int PAGE = 100;

    /**
     * A payment, with what our own receipt page shows. Razorpay's invoice page is not linked: it carries the name of the
     * Razorpay account, which other websites share.
     *
     * @param id Razorpay's payment number (the invoice's when it names no payment)
     * @param from the start of the time paid for, null when Razorpay doesn't say; so is {@code to}
     * @param test made with a test key: no money was taken
     */
    public record Payment(String id, Instant paidAt, long amountPaise, String period, Instant from, Instant to,
            boolean test) {
    }

    private final BillingSettings settings;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public Razorpay(BillingSettings settings) {
        this.settings = settings;
    }

    /** Refuses to sell a plan that would charge anything but the price this service shows. */
    void requirePlanMatchesPrice(Period period) {
        JsonNode plan = call("GET", "/plans/" + encoded(settings.planId(period)), null);
        JsonNode item = plan.path("item");
        if (item.path("amount").asLong() != settings.pricePaise(period) || !"INR".equals(item.path("currency").asString(""))
                || !period.word().equals(plan.path("period").asString("")) || plan.path("interval").asInt() != 1) {
            log.error("Razorpay plan {} is not {} paise {} in INR: it is not sold until it matches",
                    settings.planId(period), settings.pricePaise(period), period.word());
            throw new BadGatewayException("Upgrading isn't available just now. Nothing was charged.");
        }
    }

    /** {@code startAt}: when the first charge is due, null for now. */
    Subscription create(long account, Instant startAt, Period period) {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("plan_id", settings.planId(period));
        body.put("total_count", settings.cycles(period));
        body.put("customer_notify", true);
        body.put("notes", Map.of("account", String.valueOf(account)));
        Instant expires = Instant.now().plus(CHECKOUT_OPEN);
        if (startAt != null) {
            body.put("start_at", startAt.getEpochSecond());
            expires = startAt.isBefore(expires) ? startAt : expires; // past the first charge's day it is void anyway
        }
        body.put("expire_by", expires.getEpochSecond());
        return subscription(call("POST", "/subscriptions", body));
    }

    Subscription fetch(String id) {
        return subscription(call("GET", "/subscriptions/" + encoded(id), null));
    }

    void cancel(String id, boolean atCycleEnd) {
        call("POST", "/subscriptions/" + encoded(id) + "/cancel", Map.of("cancel_at_cycle_end", atCycleEnd));
    }

    List<Payment> payments(String subscription, String period) {
        List<Payment> paid = new ArrayList<>();
        // ten a page unless asked: read them all
        for (int skip = 0;; skip += PAGE) {
            JsonNode items = call("GET", "/invoices?subscription_id=" + encoded(subscription) + "&count=" + PAGE
                    + "&skip=" + skip, null).path("items");
            for (JsonNode invoice : items) {
                if ("paid".equals(invoice.path("status").asString(""))) {
                    String payment = invoice.path("payment_id").asString("");
                    paid.add(new Payment(payment.isEmpty() ? invoice.path("id").asString("") : payment,
                            time(invoice, "paid_at"), invoice.path("amount").asLong(), period,
                            time(invoice, "billing_start"), time(invoice, "billing_end"), settings.testKey()));
                }
            }
            // never more pages than there can be billing cycles
            if (items.size() < PAGE || skip >= settings.totalCount()) {
                return paid;
            }
        }
    }

    /** {@code X-Razorpay-Signature}: of the webhook's body exactly as it arrived. */
    boolean webhookSigned(byte[] body, String signature) {
        return matches(body, settings.webhookSecret(), signature);
    }

    /** What checkout hands the browser: signs the payment's and the subscription's ids. */
    boolean paymentSigned(String paymentId, String subscriptionId, String signature) {
        return matches((paymentId + "|" + subscriptionId).getBytes(StandardCharsets.UTF_8), settings.keySecret(),
                signature);
    }

    private static boolean matches(byte[] signed, String secret, String signature) {
        if (signature == null || secret.isEmpty()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(signed));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    signature.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode call(String method, String path, Object body) {
        String auth = Base64.getEncoder()
                .encodeToString((settings.keyId() + ":" + settings.keySecret()).getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create(settings.api() + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Basic " + auth).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode answer = json.readTree(response.body());
            if (response.statusCode() != 200) {
                log.warn("Razorpay {} {} answered {}: {}", method, path, response.statusCode(),
                        answer.path("error").path("description").asString(""));
                throw response.statusCode() / 100 == 4 ? new Refused() : new BadGatewayException(UNREACHABLE);
            }
            return answer;
        } catch (IOException | JacksonException e) {
            log.warn("Razorpay {} {} failed: {}", method, path, e.toString());
            throw new BadGatewayException(UNREACHABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BadGatewayException(UNREACHABLE);
        }
    }

    private static Subscription subscription(JsonNode node) {
        String id = node.path("id").asString("");
        String status = node.path("status").asString("");
        if (id.isEmpty() || status.isEmpty()) {
            throw new BadGatewayException(UNREACHABLE);
        }
        return new Subscription(id, status, node.path("paid_count").asInt(), time(node, "current_end"),
                time(node, "charge_at"), secureUrl(node, "short_url"),
                node.path("has_scheduled_changes").asBoolean(false));
    }

    private static Instant time(JsonNode node, String field) {
        long seconds = node.path(field).asLong(0);
        return seconds > 0 ? Instant.ofEpochSecond(seconds) : null;
    }

    /** A link we may put on a page: https only. */
    private static String secureUrl(JsonNode node, String field) {
        String url = node.path(field).asString("");
        return url.startsWith("https://") ? url : null;
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
