package com.kvn.promptstore.cloud;

import com.kvn.promptstore.billing.BillingSettings;
import com.kvn.promptstore.billing.Period;
import com.kvn.promptstore.billing.Razorpay;
import com.kvn.promptstore.billing.Subscriptions;
import com.kvn.promptstore.secret.AccountLimits;
import com.kvn.promptstore.secret.SaveRules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The account page's plan and billing requests (like the rest of {@code /api/account}, a signed-in browser only), and
 * Razorpay's webhook, which proves who it is by its signature.
 */
@RestController
@Profile("cloud")
class BillingController {

    static final String WEBHOOK = "/internal/razorpay";
    static final int WEBHOOK_MAX = 256 * 1024;

    /** {@code period}: monthly (also when left out) or yearly. */
    record Buy(String period) {
    }

    record Confirm(String paymentId, String subscriptionId, String signature) {
    }

    private final BillingSettings billing;
    private final Subscriptions subscriptions;
    private final SaveRules rules;
    private final AccountSchemas schemas;
    private final long freeBytes;

    BillingController(BillingSettings billing, Subscriptions subscriptions, SaveRules rules, AccountSchemas schemas,
            @Value("${promptstore.storage.max-bytes:0}") long freeBytes) {
        this.freeBytes = freeBytes;
        this.schemas = schemas;
        this.billing = billing;
        this.subscriptions = subscriptions;
        this.rules = rules;
    }

    @GetMapping("/api/account/billing")
    Map<String, Object> view(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        schemas.prepare(me.id()); // it counts the account's chats: the first request after an upgrade may be this one
        return Tenant.call(AccountSchemas.name(me.id()), () -> {
            AccountLimits.Limits limits = rules.limits();
            Subscriptions.State state = subscriptions.state(me.id());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("billing", billing.on());
            view.put("plan", state.pro() ? "pro" : "free");
            view.put("chats", rules.storedChats());
            view.put("chatLimit", limits.maxChats() > 0 ? limits.maxChats() : null);
            view.put("warnAt", limits.maxChats() > 0 ? limits.maxChats() - limits.maxChats() / 10 : null);
            view.put("storageBytes", rules.storedBytes());
            view.put("storageLimit", limits.maxBytes());
            view.put("pricePaise", billing.pricePaise());
            view.put("yearlyPricePaise", billing.yearlyOn() ? billing.yearlyPricePaise() : null);
            view.put("period", state.period());
            // what Free holds, whichever plan this account has: the page shows the plans side by side
            view.put("freeChatLimit", billing.on() ? billing.freeChats() : null);
            view.put("freeStorageBytes", freeBytes);
            view.put("proStorageBytes", billing.proBytes());
            view.put("renewsOn", state.renewsOn());
            view.put("endsOn", state.endsOn());
            view.put("paymentFailed", state.paymentFailed());
            view.put("fixUrl", state.fixUrl());
            view.put("waiting", state.waiting());
            view.put("canSubscribe", state.canSubscribe());
            view.put("canCancel", state.canCancel());
            return view;
        });
    }

    @PostMapping("/api/account/billing/checkout")
    Subscriptions.Checkout checkout(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me,
            @RequestBody Buy asked) {
        return subscriptions.start(me.id(), Period.of(asked.period()));
    }

    @PostMapping("/api/account/billing/confirm")
    Map<String, Object> confirm(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me, @RequestBody Confirm paid) {
        subscriptions.confirm(me.id(), paid.paymentId(), paid.subscriptionId(), paid.signature());
        return view(me);
    }

    @PostMapping("/api/account/billing/cancel")
    Map<String, Object> cancel(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        subscriptions.cancel(me.id());
        return view(me);
    }

    @GetMapping("/api/account/billing/payments")
    List<Razorpay.Payment> payments(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        return subscriptions.payments(me.id());
    }

    /** The body is read as bytes: the signature is of exactly what was sent. */
    @PostMapping(WEBHOOK)
    ResponseEntity<Void> webhook(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(WEBHOOK_MAX + 1);
        if (body.length > WEBHOOK_MAX) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        }
        subscriptions.notice(body, request.getHeader("X-Razorpay-Signature"), request.getHeader("x-razorpay-event-id"));
        return ResponseEntity.ok().build();
    }
}
