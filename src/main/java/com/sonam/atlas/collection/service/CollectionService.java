package com.sonam.atlas.collection.service;

import com.sonam.atlas.entity.repository.AtlasRepository;
import com.sonam.atlas.sharing.service.AccessService;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class CollectionService {
    private static final Logger log = LoggerFactory.getLogger(CollectionService.class);
    private final AtlasRepository atlasRepository;
    private final AccessService accessService;
    private final TransactionalOperator transactionalOperator;

    public CollectionService(AtlasRepository atlasRepository, AccessService accessService, TransactionalOperator transactionalOperator) {
        this.atlasRepository = atlasRepository;
        this.accessService = accessService;
        this.transactionalOperator = transactionalOperator;
    }

    public Flux<Map<String, Object>> list() {
        return accessService.actor()
                .flatMapMany(actor -> atlasRepository.query("SELECT id,name,created_at,map_level,map_order FROM atlas_collection WHERE owner_key=:actor ORDER BY name_key,id", Map.of("actor", actor)))
                .concatMap(collection -> atlasRepository.query("SELECT entity_id FROM atlas_collection_entity WHERE collection_id=:id ORDER BY entity_id", Map.of("id", collection.get("id")))
                        .concatMap(member -> accessService.permissions("ENTITY", member.get("entity_id").toString())
                                .map(permission -> member.get("entity_id").toString()))
                        .collectList()
                        .map(entityIds -> {
                            collection.put("entity_ids", entityIds);
                            return collection;
                        }));
    }

    public Mono<Map<String, String>> create(String name) {
        String normalized = normalizeName(name);
        String id = UUID.randomUUID().toString();
        return accessService.actor()
                .flatMap(actor -> atlasRepository.execute("INSERT INTO atlas_collection (id,owner_key,name,name_key,created_at) VALUES (:id,:owner,:name,:key,:created)",
                        Map.of("id", id, "owner", actor, "name", normalized, "key", normalized.toLowerCase(Locale.ROOT), "created", Instant.now().toString())))
                .onErrorMap(DataIntegrityViolationException.class, exception -> duplicateName())
                .thenReturn(Map.of("id", id));
    }

    public Mono<Map<String, String>> rename(String collectionId, String name) {
        String normalized = normalizeName(name);
        return requireOwner(collectionId)
                .then(atlasRepository.execute("UPDATE atlas_collection SET name=:name,name_key=:key WHERE id=:id",
                        Map.of("id", collectionId, "name", normalized, "key", normalized.toLowerCase(Locale.ROOT))))
                .onErrorMap(DataIntegrityViolationException.class, exception -> duplicateName())
                .thenReturn(Map.of("id", collectionId));
    }

    public Mono<Map<String, String>> updateLevel(String collectionId, Integer level) {
        accessService.validate(level == null || (level >= -100 && level <= 100), "Map level must be an integer between -100 and 100, or empty for automatic");
        String sql = level == null
                ? "UPDATE atlas_collection SET map_level=NULL WHERE id=:id"
                : "UPDATE atlas_collection SET map_level=:level WHERE id=:id";
        Map<String, ?> parameters = level == null ? Map.of("id", collectionId) : Map.of("id", collectionId, "level", level);
        return requireOwner(collectionId)
                .then(atlasRepository.execute(sql, parameters))
                .thenReturn(Map.of("id", collectionId));
    }

    public Mono<Map<String, String>> updateOrder(String collectionId, Integer order) {
        accessService.validate(order == null || (order >= -100 && order <= 100), "Collection order must be an integer between -100 and 100, or empty for automatic");
        String sql = order == null
                ? "UPDATE atlas_collection SET map_order=NULL WHERE id=:id"
                : "UPDATE atlas_collection SET map_order=:order WHERE id=:id";
        Map<String, ?> parameters = order == null ? Map.of("id", collectionId) : Map.of("id", collectionId, "order", order);
        return requireOwner(collectionId)
                .then(atlasRepository.execute(sql, parameters))
                .thenReturn(Map.of("id", collectionId));
    }

    public Mono<Map<String, String>> addEntity(String collectionId, String entityId) {
        return requireOwner(collectionId)
                .then(accessService.require("ENTITY", entityId, "READ"))
                .then(atlasRepository.execute("MERGE INTO atlas_collection_entity (collection_id,entity_id) KEY(collection_id,entity_id) VALUES (:collection,:entity)",
                        Map.of("collection", collectionId, "entity", entityId)))
                .thenReturn(Map.of("status", "added"));
    }

    public Mono<Map<String, String>> removeEntity(String collectionId, String entityId) {
        // Removing a stale membership remains possible after entity access has been revoked.
        return requireOwner(collectionId)
                .then(atlasRepository.execute("DELETE FROM atlas_collection_entity WHERE collection_id=:collection AND entity_id=:entity",
                        Map.of("collection", collectionId, "entity", entityId)))
                .thenReturn(Map.of("status", "removed"));
    }

    public Mono<Map<String, String>> delete(String collectionId) {
        Map<String, String> parameters = Map.of("id", collectionId);
        return requireOwner(collectionId)
                .then(atlasRepository.query("SELECT id FROM atlas_link WHERE to_collection_id=:id OR from_collection_id=:id", parameters).hasElements()
                        .flatMap(referenced -> {
                            if (referenced) {
                                return Mono.error(collectionInUse());
                            }
                            return atlasRepository.execute("DELETE FROM atlas_collection_entity WHERE collection_id=:id", parameters)
                                    .then(atlasRepository.execute("DELETE FROM atlas_collection WHERE id=:id", parameters));
                        })
                        .thenReturn(Map.of("deleted", collectionId))
                        .as(transactionalOperator::transactional)
                        .onErrorMap(DataIntegrityViolationException.class, exception -> collectionInUse()));
    }

    private Mono<Void> requireOwner(String collectionId) {
        return accessService.requireCollectionOwner(collectionId);
    }

    private ResponseStatusException collectionInUse() {
        log.warn("Collection deletion rejected: collection is a connection target");
        return new ResponseStatusException(HttpStatus.CONFLICT, "Delete connections to this collection before deleting the collection");
    }

    private String normalizeName(String name) {
        accessService.validate(name != null && !name.isBlank() && name.length() <= 100, "Collection name is required (maximum 100 characters)");
        return name.trim();
    }

    private ResponseStatusException duplicateName() {
        log.warn("Collection request rejected: duplicate name");
        return new ResponseStatusException(HttpStatus.CONFLICT, "You already have a collection with this name");
    }
}
