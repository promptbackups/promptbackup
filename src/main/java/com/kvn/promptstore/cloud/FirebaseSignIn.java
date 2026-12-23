package com.kvn.promptstore.cloud;

import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import java.util.List;

/** Firebase Authentication ID tokens: signed by Google, for our project, not expired. */
final class FirebaseSignIn {

    private static final String KEYS =
            "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

    private FirebaseSignIn() {
    }

    static JwtDecoder decoder(String project) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(KEYS).build();
        decoder.setJwtValidator(validator(project));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> validator(String project) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer("https://securetoken.google.com/" + project),
                new JwtClaimValidator<List<String>>("aud", audience -> audience != null && audience.contains(project)));
    }
}
