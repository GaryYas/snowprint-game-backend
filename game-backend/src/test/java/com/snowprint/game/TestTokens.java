package com.snowprint.game;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Test identity provider: signs tokens like the mock token issuer does. Its public key is served
 * by WireMock as the JWK set, so the application verifies these tokens exactly as in production.
 */
final class TestTokens {

    static final String ISSUER = "snowprint-mock-auth";
    static final String AUDIENCE = "snowprint-game-api";

    /** The key the application trusts (published by WireMock as the JWK set). */
    static final RSAKey KEY = generateKey();
    /** A key the application doesn't know, for tokens with a wrong signature. */
    static final RSAKey UNKNOWN_KEY = generateKey();

    private TestTokens() {
    }

    /** A valid token for the player, issued at {@code now} and valid for one hour. */
    static String forPlayer(String playerId, Instant now) {
        return sign(KEY, playerId, ISSUER, AUDIENCE, now, now.plus(Duration.ofHours(1)));
    }

    /** A token with exactly these claims; {@code null} leaves a claim out. */
    static String sign(RSAKey key, String playerId, String issuer, String audience, Instant issuedAt,
                       Instant expiresAt) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(playerId)
                .audience(audience)
                .issueTime(Date.from(issuedAt))
                .expirationTime(expiresAt == null ? null : Date.from(expiresAt))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        try {
            jwt.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return jwt.serialize();
    }

    /** The public key set the application fetches (only {@link #KEY}). */
    static String publicKeys() {
        return new JWKSet(KEY.toPublicJWK()).toString();
    }

    private static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
