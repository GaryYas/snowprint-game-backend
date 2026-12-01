package com.snowprint.mocks.auth;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Mock identity provider endpoints: get a token for a player, and the public key to verify it. */
@RestController
class AuthController {

    record TokenResponse(String accessToken, String tokenType, long expiresIn) {
    }

    private final TokenIssuer tokens;

    AuthController(TokenIssuer tokens) {
        this.tokens = tokens;
    }

    /**
     * Issues an access token for the player, e.g. {@code curl -X POST localhost:8081/auth/token/alice}.
     *
     * @param playerId the player the token is for
     * @return the token, its type ({@code Bearer}) and its lifetime in seconds
     */
    @PostMapping("/auth/token/{playerId}")
    TokenResponse token(@PathVariable String playerId) {
        return new TokenResponse(tokens.issue(playerId), "Bearer", tokens.tokenTtl().toSeconds());
    }

    /**
     * Publishes the public key the game backend uses to verify tokens (cached there and refreshed
     * in the background).
     *
     * @return the JWK set
     */
    @GetMapping("/.well-known/jwks.json")
    Map<String, Object> publicKeys() {
        return tokens.publicKeys();
    }
}
