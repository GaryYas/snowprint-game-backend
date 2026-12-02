package com.snowprint.game.security;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * JWT authentication (OAuth2 resource server). Every game endpoint needs a valid access token
 * from the identity provider, and the token's subject must be the {@code playerId} in the URL:
 * a player can only act as themselves. Tokens are verified locally with the provider's public
 * keys, which are cached and refreshed in the background, so there is no call to the provider
 * per request and a provider outage doesn't stop verification.
 * Stateless: no sessions, no cookies, so no CSRF protection is needed. Can be switched off with
 * {@code game.security.enabled=false}.
 */
@Configuration
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    /** The hand-written API description and the Swagger UI page and assets that show it. */
    private static final String[] API_DOCS = {"/openapi.yaml", "/swagger-ui.html", "/webjars/swagger-ui/**"};

    /** The game endpoints: open only to the player named in the URL. */
    private static final RequestMatcher[] GAME_ROUTES = Arrays.stream(new String[] {
                    "/getPlayer/{playerId}", "/startBattle/{playerId}/**", "/completeBattle/{playerId}/**"})
            .map(PathPatternRequestMatcher.withDefaults()::matcher)
            .toArray(RequestMatcher[]::new);
    private static final Duration KEY_CACHE_TTL = Duration.ofMinutes(5);
    private static final Duration KEY_OUTAGE_TOLERANCE = Duration.ofHours(24);
    private static final int KEY_SET_SIZE_LIMIT = 50 * 1024;

    /**
     * The provider's public keys: cached for 5 minutes and refreshed in the background shortly
     * before they expire, so requests don't wait on the provider. If the provider is down, the
     * last fetched keys stay in use for up to 24 h instead of failing every request. A token naming
     * an unknown key (e.g. after key rotation) fetches the keys again. Fetched with the same
     * connect and read timeouts as every other external call, so a slow provider can't hold
     * requests. A bean of its own so Spring closes it (and its refresh thread) on shutdown.
     *
     * @param properties the security and external-call settings
     * @return the key source used to verify token signatures
     * @throws MalformedURLException if the configured key URL is invalid
     */
    @Bean
    JWKSource<SecurityContext> jwtSigningKeys(GameProperties properties) throws MalformedURLException {
        GameProperties.External external = properties.external();
        int connectMillis = (int) external.connectTimeout().toMillis();
        int readMillis = (int) external.readTimeout().toMillis();
        return JWKSourceBuilder.<SecurityContext>create(
                        URI.create(properties.security().jwkSetUri()).toURL(),
                        new DefaultResourceRetriever(connectMillis, readMillis, KEY_SET_SIZE_LIMIT))
                .cache(KEY_CACHE_TTL.toMillis(), connectMillis + readMillis)
                .refreshAheadCache(true)
                .outageTolerant(KEY_OUTAGE_TOLERANCE.toMillis())
                .rateLimited(false)
                .build();
    }

    /**
     * Verifies a token's signature (RS256) with the provider's public keys, and its issuer and
     * lifetime against our clock (with the default 60 s tolerance for clock differences). The token
     * must name a player ({@code sub}) and be meant for this API ({@code aud}): a token the same
     * provider issued for another service is refused.
     *
     * @param properties the security settings
     * @param clock      the application clock
     * @param keys       the provider's public keys
     * @return the decoder used by the resource server
     */
    @Bean
    JwtDecoder jwtDecoder(GameProperties properties, Clock clock, JWKSource<SecurityContext> keys) {
        GameProperties.Security security = properties.security();
        // The same processor Spring's NimbusJwtDecoder builder makes, with our key source.
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(JOSEObjectType.JWT, null));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        processor.setJWTClaimsSetVerifier((claims, context) -> { });   // claims are checked by the validators below
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        JwtTimestampValidator lifetime = new JwtTimestampValidator();
        lifetime.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                lifetime,
                new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),   // no token valid forever
                new JwtIssuerValidator(security.issuer()),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, sub -> sub != null && !sub.isBlank()),
                new JwtAudienceValidator(security.audience())));
        return decoder;
    }

    /**
     * The security rules of the HTTP API: the game routes ({@code GAME_ROUTES}) only for the
     * player named in the URL; health, metrics and the API docs open; everything else denied. A denied request
     * gets 403 {@code PLAYER_MISMATCH} on a game route and 403 {@code ACCESS_DENIED} elsewhere.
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
            boolean gameRoute = Arrays.stream(GAME_ROUTES).anyMatch(route -> route.matches(request));
            writeProblem(request, response, json, HttpStatus.FORBIDDEN,
                    gameRoute ? "PLAYER_MISMATCH" : "ACCESS_DENIED",
                    gameRoute ? "the access token belongs to another player" : "this route is not available");
        };
        return http
                .authorizeHttpRequests(requests -> requests
                        // Health and metrics: in production on a separate, internal management port.
                        .requestMatchers("/actuator/**", "/error").permitAll()
                        // API description (static/openapi.yaml) and Swagger UI, unless switched off.
                        .requestMatchers(API_DOCS).access((authentication, context) ->
                                new AuthorizationDecision(properties.security().apiDocs()))
                        .requestMatchers(GAME_ROUTES).access(ownPlayer())
                        // Allowlist: a new route is closed until it gets its own rule here.
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(denied)
                        // By default Spring rethrows a token that couldn't be checked, which ends up as
                        // Boot's generic 500. Send it to our entry point instead.
                        .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                            @Override
                            public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                                var failures = new AuthenticationEntryPointFailureHandler(unauthenticated);
                                failures.setRethrowAuthenticationServiceException(false);
                                filter.setAuthenticationFailureHandler(failures);
                                return filter;
                            }
                        }))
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

    /**
     * 401 with {@code WWW-Authenticate: Bearer ...} as the standard requires, and our error body;
     * 503 {@code AUTH_UNAVAILABLE} when the token couldn't be checked at all (our outage, not a bad token).
     */
    private record ProblemEntryPoint(ObjectMapper json) implements AuthenticationEntryPoint {
        private static final AuthenticationEntryPoint BEARER = new BearerTokenAuthenticationEntryPoint();

        @Override
        public void commence(HttpServletRequest request, HttpServletResponse response,
                             AuthenticationException e) throws IOException, ServletException {
            if (e instanceof AuthenticationServiceException) {
                log.error("Access tokens can't be verified: {}", e.getMessage());
                response.setHeader(HttpHeaders.RETRY_AFTER, "1");
                writeProblem(request, response, json, HttpStatus.SERVICE_UNAVAILABLE, "AUTH_UNAVAILABLE",
                        "access tokens can't be verified right now; retry shortly");
                return;
            }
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
