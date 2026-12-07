package com.sonam.atlas.security;

import java.util.Map;
import org.springframework.security.core.Authentication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.server.DefaultServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationFailureHandler;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationSuccessHandler;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationEntryPoint;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.authentication.logout.DelegatingServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.SecurityContextServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.WebSessionServerLogoutHandler;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private final String issuer;

    public SecurityConfig(@Value("${atlas.security.issuer}") String issuer) {
        this.issuer = issuer;
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http,
                                                        ReactiveClientRegistrationRepository clientRegistrationRepository) {
        DefaultServerOAuth2AuthorizationRequestResolver resolver = new DefaultServerOAuth2AuthorizationRequestResolver(clientRegistrationRepository);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return http.authorizeExchange(exchanges -> exchanges
                        .pathMatchers("/login.html", "/login.js", "/account.html", "/account.js", "/app.css", "/oauth2/**", "/login/oauth2/**", "/error").permitAll()
                        .pathMatchers("/api/session", "/api/csrf", "/logout").authenticated()
                        .anyExchange().access((authentication, context) -> authentication
                                .<AuthorizationResult>map(auth -> {
                                    boolean allowed = auth.isAuthenticated() && auth.getPrincipal() instanceof OidcUser user
                                            && user.getIssuer() != null && issuer.equals(user.getIssuer().toString());
                                    if (!allowed) {
                                        log.warn("Workspace access denied: a valid configured-issuer account is required");
                                    }
                                    return new AuthorizationDecision(allowed);
                                })
                                .defaultIfEmpty(new AuthorizationDecision(false))))
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((exchange, exception) -> {
                    if (exchange.getRequest().getPath().value().startsWith("/api/")) {
                        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                        return exchange.getResponse().setComplete();
                    }
                    return new RedirectServerAuthenticationEntryPoint("/login.html").commence(exchange, exception);
                }))
                .oauth2Login(login -> login.authorizationRequestResolver(resolver)
                        .authenticationSuccessHandler(new RedirectServerAuthenticationSuccessHandler("/account.html"))
                        .authenticationFailureHandler((exchange, exception) -> {
                            String code = exception instanceof OAuth2AuthenticationException oauth
                                    ? oauth.getError().getErrorCode() : "authentication_failed";
                            if (code == null || !code.matches("[a-zA-Z0-9_]{1,80}")) {
                                code = "authentication_failed";
                            }
                            log.warn("OpenIssuer login failed: code={}, exception={}", code, exception.getClass().getSimpleName());
                            Throwable cause = exception.getCause();
                            for (int depth = 0; cause != null && depth < 5; depth++) {
                                if (cause instanceof WebClientResponseException response) {
                                    log.warn("Login failure cause: {} (HTTP {})", cause.getClass().getSimpleName(), response.getStatusCode().value());
                                } else {
                                    log.warn("Login failure cause: {}", cause.getClass().getSimpleName());
                                }
                                cause = cause.getCause();
                            }
                            return new RedirectServerAuthenticationFailureHandler("/login.html?error=" + code)
                                    .onAuthenticationFailure(exchange, exception);
                        }))
                .logout(logout -> logout.logoutHandler(new DelegatingServerLogoutHandler(
                                new SecurityContextServerLogoutHandler(), new WebSessionServerLogoutHandler()))
                        .logoutSuccessHandler((exchange, authentication) -> {
                    exchange.getExchange().getResponse().setStatusCode(HttpStatus.NO_CONTENT);
                    return exchange.getExchange().getResponse().setComplete();
                }))
                .build();
    }

    @Bean
    public RouterFunction<ServerResponse> sessionRoutes() {
        return RouterFunctions.route()
                .GET("/api/session", request -> request.principal().cast(Authentication.class)
                        .flatMap(authentication -> {
                            if (!(authentication.getPrincipal() instanceof OidcUser user)) {
                                return ServerResponse.status(403).build();
                            }
                            return ServerResponse.ok().bodyValue(Map.of("subject", user.getSubject(),
                                    "issuer", user.getIssuer().toString(), "workspaceAllowed", user.getIssuer() != null && issuer.equals(user.getIssuer().toString())));
                        }))
                .GET("/api/csrf", request -> {
                    Mono<CsrfToken> token = request.exchange().getAttribute(CsrfToken.class.getName());
                    if (token == null) {
                        return ServerResponse.status(503).build();
                    }
                    return token.flatMap(value -> ServerResponse.ok().bodyValue(Map.of("header", value.getHeaderName(), "token", value.getToken())));
                })
                .build();
    }
}
