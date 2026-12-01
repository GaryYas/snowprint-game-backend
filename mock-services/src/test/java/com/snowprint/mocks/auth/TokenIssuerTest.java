package com.snowprint.mocks.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import com.nimbusds.jose.jwk.JWKSet;
import com.snowprint.mocks.MockProperties;

class TokenIssuerTest {

    @Test
    void issuedTokensVerifyWithThePublishedKey() throws Exception {
        TokenIssuer issuer = new TokenIssuer(new MockProperties(Map.of(), List.of(),
                new MockProperties.Auth("test-issuer", "test-api", Duration.ofMinutes(30))));

        String token = issuer.issue("alice");
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withPublicKey(JWKSet.parse(issuer.publicKeys()).getKeys().get(0).toRSAKey().toRSAPublicKey())
                .build();
        Jwt jwt = decoder.decode(token);

        assertThat(jwt.getSubject()).isEqualTo("alice");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("test-issuer");
        assertThat(jwt.getAudience()).containsExactly("test-api");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(30));
        assertThat(JWKSet.parse(issuer.publicKeys()).getKeys().get(0).isPrivate()).isFalse();
    }
}
