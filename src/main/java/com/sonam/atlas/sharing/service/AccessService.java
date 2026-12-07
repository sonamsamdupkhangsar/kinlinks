package com.sonam.atlas.sharing.service;

import com.sonam.atlas.entity.repository.AtlasRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class AccessService {
    private static final Logger log = LoggerFactory.getLogger(AccessService.class);
    private static final Map<String, String> TABLES = Map.of("ENTITY", "atlas_entity", "FIELD", "atlas_field",
            "LINK", "atlas_link", "ASSESSMENT", "atlas_assessment", "SUGGESTION", "atlas_suggestion");
    private final AtlasRepository atlasRepository;
    private final TransactionalOperator transactionalOperator;
    private final String issuer;
    private final Mono<Void> legacyMigration;

    public AccessService(AtlasRepository atlasRepository, TransactionalOperator transactionalOperator,
                         @Value("${atlas.security.issuer}") String issuer,
                         @Value("${atlas.security.owner-subject:}") String legacyOwner) {
        this.atlasRepository = atlasRepository;
        this.transactionalOperator = transactionalOperator;
        this.issuer = issuer;
        String owner = legacyOwner.isBlank() ? "" : identityKey(issuer, legacyOwner);
        // Existing records are claimed once. Changing the migration setting never transfers ownership.
        this.legacyMigration = Flux.fromIterable(TABLES.entrySet())
                .concatMap(entry -> atlasRepository.execute("INSERT INTO atlas_resource (resource_type,resource_id,owner_key) "
                        + "SELECT :type,t.id,:owner FROM " + entry.getValue() + " t WHERE NOT EXISTS "
                        + "(SELECT 1 FROM atlas_resource r WHERE r.resource_type=:type AND r.resource_id=t.id)",
                        Map.of("type", entry.getKey(), "owner", owner)))
                .then(owner.isEmpty() ? Mono.empty() : atlasRepository.execute(
                        "UPDATE atlas_resource SET owner_key=:owner WHERE owner_key=''", Map.of("owner", owner)).then())
                .as(transactionalOperator::transactional)
                .cache();
    }

    public Mono<String> actor() {
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(context -> {
                    if (context.getAuthentication() != null && context.getAuthentication().isAuthenticated()
                            && context.getAuthentication().getPrincipal() instanceof OidcUser user
                            && user.getIssuer() != null && issuer.equals(user.getIssuer().toString())) {
                        return Mono.just(identityKey(issuer, user.getSubject()));
                    }
                    return Mono.empty();
                })
                .switchIfEmpty(Mono.defer(() -> denied(HttpStatus.UNAUTHORIZED, "Valid OpenIssuer login required")))
                .flatMap(actor -> legacyMigration.thenReturn(actor));
    }

    public static String identityKey(String issuer, String subject) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((issuer + "\u0000" + subject).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public String subjectKey(String subject) {
        validate(subject != null && !subject.isBlank() && subject.length() <= 300, "Enter an exact account subject (maximum 300 characters)");
        return identityKey(issuer, subject.trim());
    }

    public Mono<Void> create(String type, String id, Mono<?> insertion) {
        validate(TABLES.containsKey(type), "Unknown resource type");
        return actor().flatMap(actor -> insertion.then(atlasRepository.execute(
                        "INSERT INTO atlas_resource (resource_type,resource_id,owner_key) VALUES (:type,:id,:actor)",
                        Map.of("type", type, "id", id, "actor", actor))).then()
                        .as(transactionalOperator::transactional));
    }

    public Mono<Map<String, Object>> permissions(String type, String id) {
        validate(TABLES.containsKey(type), "Unknown resource type");
        return actor().flatMap(actor -> atlasRepository.query("SELECT r.owner_key, "
                        + "CASE WHEN r.owner_key=:actor THEN TRUE ELSE FALSE END AS can_manage, "
                        + "CASE WHEN r.owner_key=:actor OR EXISTS (SELECT 1 FROM atlas_share s "
                        + "WHERE s.resource_type=r.resource_type AND s.resource_id=r.resource_id AND s.permission='EDIT' AND "
                        + granteeCondition() + ") THEN TRUE ELSE FALSE END AS can_edit "
                        + "FROM atlas_resource r WHERE r.resource_type=:type AND r.resource_id=:id AND "
                        + "(r.owner_key=:actor OR EXISTS (SELECT 1 FROM atlas_share s WHERE s.resource_type=r.resource_type "
                        + "AND s.resource_id=r.resource_id AND " + granteeCondition() + "))",
                        Map.of("type", type, "id", id, "actor", actor)).next()
                .map(row -> {
                    row.remove("owner_key");
                    return row;
                }));
    }

    private String granteeCondition() {
        return "(s.grantee_type='ALL' OR (s.grantee_type='USER' AND s.grantee_id=:actor) OR "
                + "(s.grantee_type='GROUP' AND EXISTS (SELECT 1 FROM atlas_group g WHERE g.id=s.grantee_id "
                + "AND (g.owner_key=:actor OR EXISTS (SELECT 1 FROM atlas_group_member m "
                + "WHERE m.group_id=g.id AND m.member_key=:actor)))))";
    }

    public Mono<Boolean> ownsCollection(String collectionId) {
        return actor().flatMap(actor -> atlasRepository.query(
                        "SELECT id FROM atlas_collection WHERE id=:id AND owner_key=:actor",
                        Map.of("id", collectionId, "actor", actor)).hasElements());
    }

    public Mono<Void> requireCollectionOwner(String collectionId) {
        return ownsCollection(collectionId)
                .filter(Boolean::booleanValue)
                .switchIfEmpty(Mono.defer(() -> denied(HttpStatus.NOT_FOUND, "Collection not found or access denied")))
                .then();
    }

    public Mono<Void> require(String type, String id, String permission) {
        return permissions(type, id)
                .filter(row -> permission.equals("READ") || Boolean.TRUE.equals(row.get(permission.equals("OWNER") ? "can_manage" : "can_edit")))
                .switchIfEmpty(Mono.defer(() -> denied(HttpStatus.NOT_FOUND, "Record not found or access denied")))
                .then();
    }

    public Flux<Map<String, Object>> visible(String type, Flux<Map<String, Object>> records) {
        return actor().thenMany(records.concatMap(row -> permissions(type, row.get("id").toString())
                .map(permissions -> {
                    Map<String, Object> result = new LinkedHashMap<>(row);
                    result.putAll(permissions);
                    return result;
                })));
    }

    public <T> Mono<T> denied(HttpStatus status, String message) {
        log.warn("Access rejected: {}", message);
        return Mono.error(new ResponseStatusException(status, message));
    }

    public void validate(boolean valid, String message) {
        if (!valid) {
            log.warn("Sharing request rejected: {}", message);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }
}
