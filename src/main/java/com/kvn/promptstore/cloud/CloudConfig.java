package com.kvn.promptstore.cloud;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import com.kvn.promptstore.billing.BillingSettings;
import com.kvn.promptstore.billing.Razorpay;
import com.kvn.promptstore.billing.Subscriptions;
import com.kvn.promptstore.secret.AccountLimits;
import com.kvn.promptstore.secret.SaveRules;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Everything the {@code cloud} profile adds; the desktop edition has none of it. */
@Configuration(proxyBeanMethods = false)
@Profile("cloud")
@Import({AccountController.class, JobsController.class, BillingController.class, DesktopSignInController.class,
        LegalController.class})
@EnableConfigurationProperties(BillingSettings.class)
class CloudConfig {

    /** Every connection the app borrows is scoped to the bound account. */
    @Bean
    static BeanPostProcessor tenantScopedDataSource() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof DataSource dataSource && !(bean instanceof TenantDataSource)
                        ? new TenantDataSource(dataSource) : bean;
            }
        };
    }

    @Bean
    FilterRegistrationBean<BodyGuardFilter> bodyGuard(SaveRules rules) {
        var registration = new FilterRegistrationBean<>(new BodyGuardFilter(rules));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 11); // inside the account bound by the door before it
        return registration;
    }

    @Bean
    ApplicationRunner controlSchema(DataSource dataSource) {
        return args -> {
            AccountStore.migrate(dataSource);
            AccountSchemas.keepPublicEmpty(dataSource); // after the startup migrations have built public
        };
    }

    @Bean
    Subscriptions subscriptions(JdbcClient jdbc, BillingSettings billing) {
        return new Subscriptions(jdbc, new Razorpay(billing), billing);
    }

    @Bean
    AccountLimits planLimits(Subscriptions subscriptions, BillingSettings billing,
            @Value("${promptstore.storage.max-bytes:0}") long freeBytes) {
        return new PlanLimits(subscriptions, billing, freeBytes);
    }

    @Bean
    AccountStore accountStore(JdbcClient jdbc) {
        return new AccountStore(jdbc);
    }

    @Bean
    TokenService tokenService(JdbcClient jdbc) {
        return new TokenService(jdbc);
    }

    @Bean
    AccountSchemas accountSchemas(DataSource dataSource) {
        return new AccountSchemas(dataSource);
    }

    @Bean
    SessionService sessionService(JdbcClient jdbc) {
        return new SessionService(jdbc);
    }

    @Bean
    JwtDecoder firebaseDecoder(@Value("${promptstore.cloud.firebase-project:promptbackups}") String project) {
        return FirebaseSignIn.decoder(project);
    }

    /** Anyone may sign up except these addresses, whose sessions and tokens stop working too. */
    @Bean
    Set<String> blockedEmails(@Value("${promptstore.cloud.blocked:}") String blocked) {
        return Arrays.stream(blocked.split(",")).map(e -> e.strip().toLowerCase(Locale.ROOT))
                .filter(e -> !e.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    @Bean
    FilterRegistrationBean<BearerAuthFilter> bearerAuth(TokenService tokens, SessionService sessions,
            AccountSchemas schemas, Set<String> blockedEmails) {
        var registration = new FilterRegistrationBean<>(
                new BearerAuthFilter(tokens, sessions, schemas, blockedEmails));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10); // after the Host and Origin check
        return registration;
    }
}
