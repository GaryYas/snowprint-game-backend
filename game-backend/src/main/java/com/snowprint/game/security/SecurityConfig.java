package com.snowprint.game.security;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * JWT authentication (OAuth2 resource server). Every game endpoint needs a valid access token
 * from the identity provider, and the token's subject must be the {@code playerId} in the URL:
 * a player can only act as themselves. Tokens are verified locally with the provider's public
 * key, which is fetched once and cached, so there is no call to the provider per request.
 * Stateless: no sessions, no cookies, so no CSRF protection is needed. Can be switched off with
 * {@code game.security.enabled=false}.
 */
@Configuration
class SecurityConfig {

    private static final Pattern GAME_ROUTE = Pattern.compile("/(getPlayer|startBattle|completeBattle)/");

    /**
     * Verifies a token's signature with the provider's public keys, and its issuer and lifetime
     * against our clock (with the default 60 s tolerance for clock differences). The token must
     * name a player ({@code sub}) and be meant for this API ({@code aud}): a token the same provider
     * issued for another service is refused.
     * <p>
     * The public keys are fetched with the same connect and read timeouts as every other external
     * call, so a slow provider can't hold requests.
     *
     * @param properties     the security settings
     * @param clock          the application clock
     * @param requestFactory the HTTP client with timeouts, shared with the external clients
     * @return the decoder used by the resource server
     */
    @Bean
    JwtDecoder jwtDecoder(GameProperties properties, Clock clock, JdkClientHttpRequestFactory requestFactory) {
        GameProperties.Security security = properties.security();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(security.jwkSetUri())
                .restOperations(new RestTemplate(requestFactory))
                .build();
        JwtTimestampValidator lifetime = new JwtTimestampValidator();
        lifetime.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                lifetime,
                new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),   // no token valid forever
                new JwtIssuerValidator(security.issuer()),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, sub -> sub != null && !sub.isBlank()),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        aud -> aud != null && aud.contains(security.audience()))));
        return decoder;
    }

    /**
     * The security rules of the HTTP API.
     *
     * @param http       Spring Security's builder
     * @param properties the security settings
     * @param json       for writing error bodies
     * @return the filter chain
     * @throws Exception if the configuration is invalid
     */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, GameProperties properties, ObjectMapper json)
            throws Exception {
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable());
        if (!properties.security().enabled()) {
            return http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll()).build();
        }

        AuthenticationEntryPoint unauthenticated = new ProblemEntryPoint(json);
        AccessDeniedHandler denied = (request, response, e) -> {
            if (GAME_ROUTE.matcher(request.getRequestURI()).lookingAt()) {
                writeProblem(request, response, json, HttpStatus.FORBIDDEN, "PLAYER_MISMATCH",
                        "the access token belongs to another player");
            } else {
                writeProblem(request, response, json, HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                        "this route is not available");
            }
        };
        return http
                .authorizeHttpRequests(requests -> requests
                        // Health and metrics: in production on a separate, internal management port.
                        .requestMatchers("/actuator/**", "/error").permitAll()
                        .requestMatchers("/getPlayer/{playerId}", "/startBattle/{playerId}/**",
                                "/completeBattle/{playerId}/**").access(ownPlayer())
                        // Allowlist: a new route is closed until it gets its own rule here.
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(denied))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(denied))
                .build();
    }

    /** Allows the request only with a verified token whose subject is the {@code playerId} in the URL. */
    private static AuthorizationManager<RequestAuthorizationContext> ownPlayer() {
        return (authentication, context) -> new AuthorizationDecision(
                authentication.get() instanceof JwtAuthenticationToken token
                        && Objects.equals(token.getName(), context.getVariables().get("playerId")));
    }

    /** 401 with {@code WWW-Authenticate: Bearer ...} as the standard requires, and our error body. */
    private record ProblemEntryPoint(ObjectMapper json) implements AuthenticationEntryPoint {
        private static final AuthenticationEntryPoint BEARER = new BearerTokenAuthenticationEntryPoint();

        @Override
        public void commence(HttpServletRequest request, HttpServletResponse response,
                             AuthenticationException e) throws IOException, ServletException {
            BEARER.commence(request, response, e);
            writeProblem(request, response, json, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                    "a valid access token is required (Authorization: Bearer <token>)");
        }
    }

    private static void writeProblem(HttpServletRequest request, HttpServletResponse response, ObjectMapper json,
                                     HttpStatus status, String code, String detail) throws IOException {
        ProblemDetail problem = ApiException.problem(status, code, detail);
        problem.setInstance(URI.create(request.getRequestURI()));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }
}
