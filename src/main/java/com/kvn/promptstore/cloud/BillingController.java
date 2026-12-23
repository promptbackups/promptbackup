package com.kvn.promptstore.cloud;

import com.kvn.promptstore.billing.BillingSettings;
import com.kvn.promptstore.secret.AccountLimits;
import com.kvn.promptstore.secret.SaveRules;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** The account page's plan and billing requests: like the rest of {@code /api/account}, a signed-in browser only. */
@RestController
@Profile("cloud")
class BillingController {

    private final BillingSettings billing;
    private final SaveRules rules;
    private final JdbcClient jdbc;

    BillingController(BillingSettings billing, SaveRules rules, JdbcClient jdbc) {
        this.billing = billing;
        this.rules = rules;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/account/billing")
    Map<String, Object> view(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        return Tenant.call(AccountSchemas.name(me.id()), () -> {
            AccountLimits.Limits limits = rules.limits();
            long warnAt = limits.maxChats() - limits.maxChats() / 10;
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("billing", billing.on());
            view.put("plan", limits.maxBytes() == billing.proBytes() ? "pro" : "free");
            view.put("chats", jdbc.sql("select count(*) from prompt_entry").query(Long.class).single());
            view.put("chatLimit", limits.maxChats() > 0 ? limits.maxChats() : null);
            view.put("warnAt", limits.maxChats() > 0 ? warnAt : null);
            view.put("storageBytes", rules.storedBytes());
            view.put("storageLimit", limits.maxBytes());
            return view;
        });
    }
}
