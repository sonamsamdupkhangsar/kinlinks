package com.sonam.atlas.entity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sonam.atlas.sharing.service.AccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sonam.atlas.entity.dto.AtlasRequests.AssessmentInput;
import com.sonam.atlas.entity.dto.AtlasRequests.EntityInput;
import com.sonam.atlas.entity.dto.AtlasRequests.FieldInput;
import com.sonam.atlas.entity.dto.AtlasRequests.LinkInput;
import com.sonam.atlas.entity.dto.AtlasRequests.MapPosition;
import com.sonam.atlas.entity.dto.AtlasRequests.MapPositionsInput;
import com.sonam.atlas.entity.repository.AtlasRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class AtlasService {
    private static final Logger log = LoggerFactory.getLogger(AtlasService.class);
    private static final Set<String> ENTITY_TYPES = Set.of("PERSON", "ORGANIZATION", "PLACE", "EVENT", "PROFILE", "DOCUMENT", "OTHER");
    private static final Set<String> FIELD_TYPES = Set.of("NUMBER", "SELECT", "TAGS", "BOOLEAN", "TEXT");
    private final AtlasRepository atlasRepository;
    private final AccessService accessService;
    private final TransactionalOperator transactionalOperator;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AtlasService(AtlasRepository atlasRepository, AccessService accessService, TransactionalOperator transactionalOperator) {
        this.transactionalOperator = transactionalOperator;
        this.accessService = accessService;
        this.atlasRepository = atlasRepository;
    }

    public Mono<Map<String, Object>> snapshot() {
        return Mono.zip(entities().collectList(), fields().collectList(), links().collectList(), suggestions().collectList())
                .map(tuple -> Map.of("entities", tuple.getT1(), "fields", tuple.getT2(), "links", tuple.getT3(), "suggestions", tuple.getT4()));
    }

    public Flux<Map<String, Object>> entities() {
        return accessService.visible("ENTITY", atlasRepository.query("SELECT e.*, p.id AS photo_version FROM atlas_entity e LEFT JOIN atlas_entity_photo p ON p.id=e.cover_photo_id AND p.entity_id=e.id ORDER BY e.created_at", Map.of()))
                .map(row -> {
                    row.put("roles", readJson(row.remove("roles_json").toString()));
                    Object labelsJson = row.remove("map_labels_json");
                    Object parsedLabels = labelsJson == null ? List.of() : readJson(labelsJson.toString());
                    List<String> labels = parsedLabels instanceof List<?> values
                            ? values.stream().map(Object::toString).toList() : List.of();
                    if (labels.isEmpty() && row.get("map_label") != null && !row.get("map_label").toString().isBlank()) {
                        labels = List.of(row.get("map_label").toString());
                    }
                    row.put("map_labels", labels);
                    return row;
                });
    }

    public Flux<Map<String, Object>> mapPositions() {
        return accessService.actor().flatMapMany(owner -> atlasRepository.query(
                        "SELECT entity_id,x,y FROM atlas_map_position WHERE owner_key=:owner", Map.of("owner", owner)))
                .filterWhen(row -> accessService.permissions("ENTITY", row.get("entity_id").toString()).hasElement());
    }

    public Mono<Map<String, Integer>> saveMapPositions(MapPositionsInput input) {
        accessService.validate(input != null && input.positions() != null && input.positions().size() <= 5000,
                "Map position list is required and may contain at most 5000 entities");
        Map<String, MapPosition> positions = new LinkedHashMap<>();
        input.positions().forEach(position -> {
            accessService.validate(position != null, "Map position is required");
            String entityId = required(position.entityId(), "Entity ID", 36);
            accessService.validate(position.x() != null && position.y() != null
                            && Math.abs((long) position.x()) <= 100000 && Math.abs((long) position.y()) <= 100000,
                    "Map coordinates must be between -100000 and 100000");
            positions.put(entityId, new MapPosition(entityId, position.x(), position.y()));
        });
        return accessService.actor().flatMap(owner -> Flux.fromIterable(positions.values())
                .concatMap(position -> accessService.require("ENTITY", position.entityId(), "READ")
                        .then(atlasRepository.execute("MERGE INTO atlas_map_position (owner_key,entity_id,x,y) "
                                        + "KEY(owner_key,entity_id) VALUES (:owner,:entity,:x,:y)",
                                Map.of("owner", owner, "entity", position.entityId(), "x", position.x(), "y", position.y())))
                        .then())
                .then().as(transactionalOperator::transactional)
                .thenReturn(Map.of("saved", positions.size())));
    }

    public Mono<Map<String, Long>> resetMapPositions() {
        return accessService.actor().flatMap(owner -> atlasRepository.execute(
                        "DELETE FROM atlas_map_position WHERE owner_key=:owner", Map.of("owner", owner)))
                .map(deleted -> Map.of("deleted", deleted));
    }

    public Flux<Map<String, Object>> fields() {
        return accessService.visible("FIELD", atlasRepository.query("SELECT * FROM atlas_field ORDER BY name", Map.of()))
                .map(row -> {
                    row.put("choices", readJson(row.get("choices").toString()));
                    return row;
                });
    }

    public Flux<Map<String, Object>> links() {
        return accessService.visible("LINK", atlasRepository.query("SELECT * FROM atlas_link ORDER BY created_at", Map.of()))
                .filterWhen(row -> {
                    String sourceCollectionId = row.get("from_collection_id") == null ? "" : row.get("from_collection_id").toString();
                    String collectionId = row.get("to_collection_id") == null ? "" : row.get("to_collection_id").toString();
                    Mono<Boolean> sourceAccess = sourceCollectionId.isEmpty()
                            ? accessService.permissions("ENTITY", row.get("from_id").toString()).hasElement()
                            : accessService.ownsCollection(sourceCollectionId);
                    Mono<Boolean> targetAccess = collectionId.isEmpty()
                            ? accessService.permissions("ENTITY", row.get("to_id").toString()).hasElement()
                            : accessService.ownsCollection(collectionId);
                    return Mono.zip(sourceAccess, targetAccess)
                            .map(pair -> pair.getT1() && pair.getT2());
                });
    }

    public Flux<Map<String, Object>> suggestions() {
        return accessService.visible("SUGGESTION", atlasRepository.query("SELECT * FROM atlas_suggestion ORDER BY created_at", Map.of()));
    }

    public Mono<Map<String, Object>> createEntity(EntityInput input) {
        String name = required(input.name(), "Name", 200);
        String type = required(input.type(), "Entity type", 40);
        require(ENTITY_TYPES.contains(type), "Unsupported entity type");
        Map<String, Object> values = new LinkedHashMap<>(Map.of("id", UUID.randomUUID().toString(), "name", name,
                "type", type, "description", optional(input.description(), 4000), "url", url(input.url()), "created_at", Instant.now().toString()));
        Integer mapOrder = mapOrder(input.mapOrder());
        values.put("map_order", mapOrder == null ? -999 : mapOrder);
        Integer mapLevel = mapLevel(input.mapLevel());
        values.put("map_level", mapLevel == null ? -999 : mapLevel);
        List<String> mapLabels = normalizeMapLabels(input.mapLabels());
        List<String> collectionIds = normalizeCollectionIds(input.collectionIds());
        values.put("map_labels_json", writeJson(mapLabels));
        values.put("map_label", mapLabels.isEmpty() ? "" : mapLabels.get(0));
        List<String> roles = normalizeRoles(input.roles());
        values.put("roles_json", writeJson(roles));
        Map<String, Object> response = new LinkedHashMap<>(values);
        response.remove("roles_json");
        response.remove("map_labels_json");
        response.put("roles", roles);
        response.put("map_labels", mapLabels);
        response.put("map_order", mapOrder);
        response.put("map_level", mapLevel);
        response.put("collection_ids", collectionIds);
        String entityId = values.get("id").toString();
        Mono<Void> collectionAccess = Flux.fromIterable(collectionIds)
                .concatMap(accessService::requireCollectionOwner).then();
        Mono<Void> insertEntity = atlasRepository.execute("INSERT INTO atlas_entity "
                        + "(id,name,type,description,url,created_at,roles_json,map_order,map_level,map_label,map_labels_json) "
                        + "VALUES (:id,:name,:type,:description,:url,:created_at,:roles_json,"
                        + "CASE WHEN :map_order=-999 THEN NULL ELSE :map_order END,"
                        + "CASE WHEN :map_level=-999 THEN NULL ELSE :map_level END,:map_label,:map_labels_json)", values).then();
        Mono<Void> insertMemberships = Flux.fromIterable(collectionIds)
                .concatMap(collectionId -> atlasRepository.execute(
                        "INSERT INTO atlas_collection_entity (collection_id,entity_id) VALUES (:collection,:entity)",
                        Map.of("collection", collectionId, "entity", entityId)).then()).then();
        Mono<Void> createEntityRows = collectionAccess.then(insertEntity).then(insertMemberships);
        return accessService.create("ENTITY", entityId, createEntityRows)
                .thenReturn(response);
    }

    private Integer mapOrder(Integer mapOrder) {
        require(mapOrder == null || mapOrder >= -100 && mapOrder <= 100,
                "Map order must be between -100 and 100");
        return mapOrder;
    }

    private Integer mapLevel(Integer mapLevel) {
        require(mapLevel == null || mapLevel >= -100 && mapLevel <= 100,
                "Entity map level must be between -100 and 100");
        return mapLevel;
    }

    private List<String> normalizeRoles(List<String> roles) {
        if (roles == null) {
            return List.of();
        }
        require(roles.size() <= 20, "At most 20 roles are supported per entity");
        Map<String, String> uniqueRoles = new LinkedHashMap<>();
        for (String role : roles) {
            String normalized = required(role, "Role", 80);
            uniqueRoles.putIfAbsent(normalized.toLowerCase(Locale.ROOT), normalized);
        }
        return List.copyOf(uniqueRoles.values());
    }

    private List<String> normalizeMapLabels(List<String> labels) {
        if (labels == null) return List.of();
        require(labels.size() <= 20, "At most 20 map labels are supported per entity");
        Map<String, String> uniqueLabels = new LinkedHashMap<>();
        for (String label : labels) {
            if (label == null || label.isBlank()) continue;
            String normalized = required(label, "Map label", 100);
            uniqueLabels.putIfAbsent(normalized.toLowerCase(Locale.ROOT), normalized);
        }
        return List.copyOf(uniqueLabels.values());
    }

    private List<String> normalizeCollectionIds(List<String> collectionIds) {
        if (collectionIds == null) return List.of();
        require(collectionIds.size() <= 100, "An entity can belong to at most 100 collections");
        return collectionIds.stream().map(id -> required(id, "Collection ID", 36)).distinct().toList();
    }

    public Mono<Map<String, Object>> createField(FieldInput input) {
        String name = required(input.name(), "Field name", 100);
        String type = required(input.type(), "Field type", 30);
        require(FIELD_TYPES.contains(type), "Unsupported field type");
        List<String> choices = input.choices() == null ? List.of() : input.choices();
        require(choices.size() <= 50, "At most 50 choices are supported");
        choices = choices.stream().map(value -> required(value, "Choice", 100)).distinct().toList();
        require(!Set.of("SELECT", "TAGS").contains(type) || !choices.isEmpty(), "Select and tag fields require choices");
        double min = input.min() == null ? 1 : input.min();
        double max = input.max() == null ? 5 : input.max();
        require(Double.isFinite(min) && Double.isFinite(max) && min < max, "Minimum must be less than maximum");
        Map<String, Object> values = Map.of("id", UUID.randomUUID().toString(), "name", name, "type", type,
                "choices", writeJson(choices), "min_value", min, "max_value", max);
        return accessService.create("FIELD", values.get("id").toString(), atlasRepository.execute("INSERT INTO atlas_field VALUES (:id,:name,:type,:choices,:min_value,:max_value)", values))
                .thenReturn(Map.of("id", values.get("id")));
    }

    public Mono<Map<String, Object>> createLink(LinkInput input) {
        String fromId = optional(input.fromId(), 36);
        String sourceCollectionId = optional(input.fromCollectionId(), 36);
        require(fromId.isEmpty() != sourceCollectionId.isEmpty(), "Choose exactly one source: an entity or a collection");
        String toId = optional(input.toId(), 36);
        String collectionId = optional(input.toCollectionId(), 36);
        require(toId.isEmpty() != collectionId.isEmpty(), "Choose exactly one target: an entity or a collection");
        Map<String, Object> values = new LinkedHashMap<>(Map.ofEntries(
                Map.entry("id", UUID.randomUUID().toString()),
                Map.entry("from_id", fromId), Map.entry("from_collection_id", sourceCollectionId),
                Map.entry("to_id", toId), Map.entry("to_collection_id", collectionId),
                Map.entry("relation", required(input.relation(), "Relationship", 100)),
                Map.entry("source_url", url(input.sourceUrl())),
                Map.entry("evidence", required(input.evidence(), "Evidence or relationship note", 8000)),
                Map.entry("occurred", optional(input.occurred(), 100)),
                Map.entry("created_at", Instant.now().toString()),
                Map.entry("from_anchor", normalizeAnchor(input.fromAnchor())),
                Map.entry("to_anchor", normalizeAnchor(input.toAnchor()))));
        require(!values.get("relation").toString().equalsIgnoreCase("WORKED_AT") || fromId.isEmpty() || !fromId.equals(toId),
                "Choose a different employer: an entity cannot work at itself");
        Mono<Void> sourceAccess = sourceCollectionId.isEmpty() ? requireEntity(fromId) : accessService.requireCollectionOwner(sourceCollectionId);
        Mono<Void> targetAccess = collectionId.isEmpty() ? requireEntity(toId) : accessService.requireCollectionOwner(collectionId);
        String sourceColumn = sourceCollectionId.isEmpty() ? "from_id" : "from_collection_id";
        String targetColumn = collectionId.isEmpty() ? "to_id" : "to_collection_id";
        String sql = "INSERT INTO atlas_link (id," + sourceColumn + "," + targetColumn
                + ",relation,source_url,evidence,occurred,created_at,from_anchor,to_anchor) "
                + "VALUES (:id,:" + sourceColumn + ",:" + targetColumn
                + ",:relation,:source_url,:evidence,:occurred,:created_at,:from_anchor,:to_anchor)";
        Map<String, Object> parameters = new LinkedHashMap<>(values);
        parameters.remove(sourceCollectionId.isEmpty() ? "from_collection_id" : "from_id");
        parameters.remove(collectionId.isEmpty() ? "to_collection_id" : "to_id");
        return Mono.when(sourceAccess, targetAccess)
                .then(accessService.create("LINK", values.get("id").toString(), atlasRepository.execute(sql, parameters)))
                .thenReturn(values);
    }

    public Mono<Map<String, String>> updateLinkAnchors(String linkId, String fromAnchor, String toAnchor) {
        Map<String, Object> parameters = Map.of("id", linkId,
                "from_anchor", normalizeAnchor(fromAnchor), "to_anchor", normalizeAnchor(toAnchor));
        return accessService.require("LINK", linkId, "OWNER")
                .then(atlasRepository.execute("UPDATE atlas_link SET from_anchor=:from_anchor,to_anchor=:to_anchor WHERE id=:id", parameters))
                .flatMap(count -> count == 1
                        ? Mono.just(Map.of("updated", linkId))
                        : Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Connection not found")));
    }

    private String normalizeAnchor(String anchor) {
        String value = anchor == null || anchor.isBlank() ? "AUTO" : anchor.trim().toUpperCase(Locale.ROOT);
        require(Set.of("AUTO", "TOP", "RIGHT", "BOTTOM", "LEFT").contains(value), "Invalid connection anchor");
        return value;
    }

    public Mono<Map<String, String>> deleteLink(String linkId) {
        Map<String, String> parameters = Map.of("id", linkId);
        return accessService.require("LINK", linkId, "OWNER")
                .then(atlasRepository.execute("DELETE FROM atlas_link WHERE id=:id", parameters)
                        .flatMap(count -> {
                            if (count != 1) {
                                log.warn("Connection deletion rejected: record not found");
                                return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Connection not found"));
                            }
                            return atlasRepository.execute("DELETE FROM atlas_share WHERE resource_type='LINK' AND resource_id=:id", parameters)
                                    .then(atlasRepository.execute("DELETE FROM atlas_resource WHERE resource_type='LINK' AND resource_id=:id", parameters));
                        })
                        .thenReturn(Map.of("deleted", linkId))
                        .as(transactionalOperator::transactional));
    }

    public Flux<Map<String, Object>> assessments(String entityId) {
        return requireEntity(entityId).thenMany(accessService.visible("ASSESSMENT", atlasRepository.query(
                "SELECT * FROM atlas_assessment WHERE entity_id=:id ORDER BY created_at DESC", Map.of("id", entityId))))
                .map(row -> {
                    row.put("values", readJson(row.remove("values_json").toString()));
                    return row;
                });
    }

    public Mono<Map<String, Object>> assess(String entityId, AssessmentInput input) {
        require(input.values() != null && input.values().size() <= 100, "Assessment values are required (maximum 100)");
        String notes = optional(input.notes(), 8000);
        return requireEntity(entityId).then(fields().collectList())
                .flatMap(definitions -> {
                    Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
                    definitions.forEach(field -> byId.put(field.get("id").toString(), field));
                    input.values().forEach((id, value) -> validateValue(byId.get(id), value));
                    Map<String, Object> values = Map.of("id", UUID.randomUUID().toString(), "entity_id", entityId,
                            "values_json", writeJson(input.values()), "notes", notes, "created_at", Instant.now().toString());
                    return accessService.create("ASSESSMENT", values.get("id").toString(), atlasRepository.execute("INSERT INTO atlas_assessment VALUES (:id,:entity_id,:values_json,:notes,:created_at)", values))
                            .thenReturn(Map.of("id", values.get("id")));
                });
    }

    public Mono<Void> requireEntity(String id) {
        require(id != null, "Entity ID is required");
        return accessService.require("ENTITY", id, "READ");
    }

    public Mono<Void> requireEntityEdit(String id) {
        return accessService.require("ENTITY", id, "EDIT");
    }

    public Mono<Map<String, Object>> editEntity(String id, EntityInput input) {
        String name = required(input.name(), "Name", 200);
        String type = required(input.type(), "Entity type", 40);
        require(ENTITY_TYPES.contains(type), "Unsupported entity type");
        List<String> mapLabels = normalizeMapLabels(input.mapLabels());
        Map<String, Object> values = Map.of("id", id, "name", name, "type", type,
                "description", optional(input.description(), 4000), "url", url(input.url()),
                "roles", writeJson(normalizeRoles(input.roles())),
                "map_order", input.mapOrder() == null ? -999 : mapOrder(input.mapOrder()),
                "map_level", input.mapLevel() == null ? -999 : mapLevel(input.mapLevel()),
                "map_label", mapLabels.isEmpty() ? "" : mapLabels.get(0),
                "map_labels_json", writeJson(mapLabels));
        return requireEntityEdit(id)
                .then(atlasRepository.execute("UPDATE atlas_entity SET name=:name,type=:type,description=:description,url=:url,roles_json=:roles,"
                        + "map_order=CASE WHEN :map_order=-999 THEN NULL ELSE :map_order END,"
                        + "map_level=CASE WHEN :map_level=-999 THEN NULL ELSE :map_level END,"
                        + "map_label=:map_label,map_labels_json=:map_labels_json WHERE id=:id", values))
                .thenReturn(Map.of("id", id));
    }

    private void validateValue(Map<String, Object> field, Object value) {
        require(field != null && value != null, "Unknown assessment field or empty value");
        String type = field.get("type").toString();
        switch (type) {
            case "NUMBER" -> {
                require(value instanceof Number, "Score must be numeric");
                double number = ((Number) value).doubleValue();
                require(Double.isFinite(number) && number >= ((Number) field.get("min_value")).doubleValue()
                        && number <= ((Number) field.get("max_value")).doubleValue(), "Score is outside its configured range");
            }
            case "BOOLEAN" -> require(value instanceof Boolean, "Value must be yes or no");
            case "SELECT" -> require(value instanceof String && ((List<?>) field.get("choices")).contains(value), "Choose a configured option");
            case "TAGS" -> require(value instanceof List<?> list && list.size() <= 50
                    && ((List<?>) field.get("choices")).containsAll(list), "Tags must come from configured choices");
            case "TEXT" -> require(value instanceof String text && text.length() <= 4000, "Text must be at most 4000 characters");
            default -> require(false, "Unsupported field type");
        }
    }

    public String required(String value, String label, int max) {
        require(value != null && !value.isBlank() && value.length() <= max, label + " is required and must be at most " + max + " characters");
        return value.trim();
    }

    public String optional(String value, int max) {
        require(value == null || value.length() <= max, "Text exceeds maximum length " + max);
        return value == null ? "" : value.trim();
    }

    public String url(String value) {
        String result = optional(value, 2000);
        if (!result.isEmpty()) {
            URI uri;
            try {
                uri = URI.create(result);
            } catch (IllegalArgumentException exception) {
                log.warn("URL validation failed");
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid URL");
            }
            require(("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) && uri.getHost() != null && uri.getUserInfo() == null,
                    "Use an HTTP or HTTPS URL without credentials");
        }
        return result;
    }

    public void require(boolean valid, String message) {
        if (!valid) {
            log.warn("Request rejected: {}", message);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }

    public String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to encode stored data", exception);
        }
    }

    public Object readJson(String value) {
        try {
            return objectMapper.readValue(value, Object.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to decode stored data", exception);
        }
    }
}
