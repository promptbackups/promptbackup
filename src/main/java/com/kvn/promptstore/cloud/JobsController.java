package com.kvn.promptstore.cloud;

import com.kvn.promptstore.billing.Subscriptions;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The app sleeps when idle, so nothing inside it can keep time: Cloud Scheduler calls this hourly, signed as its own
 * service account.
 */
@RestController
@Profile("cloud")
class JobsController {

    private final JwtDecoder google;
    private final String caller;
    private final Runnable jobs;

    @Autowired
    JobsController(@Value("${promptstore.cloud.jobs-audience:}") String audience,
            @Value("${promptstore.cloud.jobs-caller:}") String caller, TenantJobs jobs, Subscriptions subscriptions) {
        this(decoder(audience), caller, () -> {
            jobs.run();
            subscriptions.reconcile(); // last: a slow Razorpay must not starve the housekeeping
        });
    }

    JobsController(JwtDecoder google, String caller, Runnable jobs) {
        this.google = google;
        this.caller = caller;
        this.jobs = jobs;
    }

    @PostMapping("/internal/jobs")
    ResponseEntity<Void> run(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String header) {
        if (!fromScheduler(header)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        // one at a time: a slow run must not be joined by the next hour's
        synchronized (this) {
            jobs.run();
        }
        return ResponseEntity.noContent().build();
    }

    private boolean fromScheduler(String header) {
        if (caller.isEmpty() || header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        try {
            Jwt token = google.decode(header.substring(7));
            return Boolean.TRUE.equals(token.getClaimAsBoolean("email_verified"))
                    && caller.equals(token.getClaimAsString("email"));
        } catch (JwtException e) {
            return false;
        }
    }

    private static JwtDecoder decoder(String audience) {
        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs").build();
        decoder.setJwtValidator(validator(audience));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> validator(String audience) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer("https://accounts.google.com"),
                new JwtClaimValidator<List<String>>("aud", a -> a != null && a.contains(audience)));
    }
}
