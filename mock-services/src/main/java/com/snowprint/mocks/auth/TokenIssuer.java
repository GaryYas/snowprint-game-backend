package com.snowprint.mocks.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.snowprint.mocks.MockProperties;

/**
 * Stands in for an identity provider (Auth0, Cognito, Keycloak): signs JWTs with an RSA key that
 * is generated at startup and publishes the public key as a JWK set. A real provider would first
 * authenticate the player; the mock issues a token to anyone who asks.
 */
@Component
public class TokenIssuer {

    private final RSAKey key;
    private final JwtEncoder encoder;
    private final String issuer;
    private final String audience;
    private final Duration tokenTtl;

    public TokenIssuer(MockProperties properties) throws JOSEException {
        this.key = new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
        this.issuer = properties.auth().issuer();
        this.audience = properties.auth().audience();
        this.tokenTtl = properties.auth().tokenTtl();
    }

    /**
     * Issues a signed access token for a player.
     *
     * @param playerId the player; becomes the token's {@code sub}
     * @return the signed JWT (RS256), valid for the configured token lifetime
     */
    public String issue(String playerId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(playerId)
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(now.plus(tokenTtl))
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(key.getKeyID()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    /**
     * Returns how long an issued token is valid.
     *
     * @return the token lifetime
     */
    public Duration tokenTtl() {
        return tokenTtl;
    }

    /**
     * Returns the public key that verifies the issued tokens.
     *
     * @return the JWK set (public key only) as JSON
     */
    public Map<String, Object> publicKeys() {
        return new JWKSet(key.toPublicJWK()).toJSONObject();
    }
}
