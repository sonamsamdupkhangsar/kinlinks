package com.sonam.atlas.security;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Loads the configured OpenIssuer discovery document on login, never from a user-supplied URL. */
@Component
public class OpenIssuerClients implements ReactiveClientRegistrationRepository {
    private static final Logger log = LoggerFactory.getLogger(OpenIssuerClients.class);
    private final Mono<ClientRegistration> clientRegistration;

    public OpenIssuerClients(WebClient.Builder builder,
                             @Value("${atlas.security.issuer}") String issuer,
                             @Value("${atlas.security.client-id}") String clientId,
                             @Value("${atlas.security.client-secret}") String clientSecret) {
        this.clientRegistration = Mono.defer(() -> {
            if (clientId.isBlank() || clientSecret.isBlank()) {
                log.warn("OpenIssuer login is not configured: client ID or secret is missing");
                return Mono.error(new IllegalStateException("Set OPENISSUER_CLIENT_ID and OPENISSUER_CLIENT_SECRET"));
            }
            URI issuerUri = URI.create(issuer);
            if (!"https".equals(issuerUri.getScheme()) || issuerUri.getHost() == null || issuerUri.getUserInfo() != null
                    || issuerUri.getQuery() != null || issuerUri.getFragment() != null) {
                log.warn("OpenIssuer issuer URL must be HTTPS");
                return Mono.error(new IllegalStateException("Invalid OpenIssuer issuer URL"));
            }
            return builder.build().get().uri(issuer + "/.well-known/openid-configuration")
                    .retrieve().bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(10))
                    .map(metadata -> registration(issuer, clientId, clientSecret, metadata));
        }).cache(Duration.ofMinutes(5));
    }

    @Override
    public Mono<ClientRegistration> findByRegistrationId(String registrationId) {
        return "openissuer".equals(registrationId) ? clientRegistration : Mono.empty();
    }

    private ClientRegistration registration(String issuer, String clientId, String clientSecret, Map<?, ?> metadata) {
        if (!issuer.equals(metadata.get("issuer"))) {
            log.warn("OpenIssuer discovery issuer did not match configuration");
            throw new IllegalStateException("Discovery issuer mismatch; check OPENISSUER_ISSUER");
        }
        return ClientRegistration.withRegistrationId("openissuer")
                .clientId(clientId)
                .clientSecret(clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email")
                .issuerUri(issuer)
                .authorizationUri(endpoint(metadata, "authorization_endpoint"))
                .tokenUri(endpoint(metadata, "token_endpoint"))
                .jwkSetUri(endpoint(metadata, "jwks_uri"))
                .userInfoUri(endpoint(metadata, "userinfo_endpoint"))
                .userNameAttributeName("sub")
                .providerConfigurationMetadata(metadata.entrySet().stream().collect(
                        Collectors.toMap(entry -> entry.getKey().toString(), Map.Entry::getValue)))
                .clientName("OpenIssuer Free")
                .build();
    }

    private String endpoint(Map<?, ?> metadata, String key) {
        Object value = metadata.get(key);
        if (!(value instanceof String endpoint) || !endpoint.startsWith("https://")) {
            log.warn("OpenIssuer discovery is missing a secure {}", key);
            throw new IllegalStateException("Discovery document is missing HTTPS " + key);
        }
        return endpoint;
    }
}
