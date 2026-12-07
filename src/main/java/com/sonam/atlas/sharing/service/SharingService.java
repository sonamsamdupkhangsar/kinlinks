package com.sonam.atlas.sharing.service;

import com.sonam.atlas.entity.repository.AtlasRepository;
import com.sonam.atlas.sharing.dto.SharingRequests.GrantInput;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class SharingService {
    private final AtlasRepository atlasRepository;
    private final AccessService accessService;

    public SharingService(AtlasRepository atlasRepository, AccessService accessService) {
        this.atlasRepository = atlasRepository;
        this.accessService = accessService;
    }

    public Flux<Map<String, Object>> groups() {
        return accessService.actor().flatMapMany(actor -> atlasRepository.query(
                "SELECT g.id,g.name,g.created_at,CASE WHEN g.owner_key=:actor THEN TRUE ELSE FALSE END AS can_manage "
                        + "FROM atlas_group g WHERE g.owner_key=:actor OR EXISTS "
                        + "(SELECT 1 FROM atlas_group_member m WHERE m.group_id=g.id AND m.member_key=:actor) ORDER BY g.name",
                Map.of("actor", actor)));
    }

    public Mono<Map<String, String>> createGroup(String name) {
        accessService.validate(name != null && !name.isBlank() && name.length() <= 100, "Group name is required (maximum 100 characters)");
        String id = UUID.randomUUID().toString();
        return accessService.actor().flatMap(actor -> atlasRepository.execute(
                        "INSERT INTO atlas_group (id,name,owner_key,created_at) VALUES (:id,:name,:actor,:created)",
                        Map.of("id", id, "name", name.trim(), "actor", actor, "created", Instant.now().toString())))
                .thenReturn(Map.of("id", id));
    }

    private Mono<Void> requireGroupOwner(String id) {
        return accessService.actor().flatMap(actor -> atlasRepository.query(
                        "SELECT id FROM atlas_group WHERE id=:id AND owner_key=:actor", Map.of("id", id, "actor", actor)).next())
                .switchIfEmpty(Mono.defer(() -> accessService.denied(HttpStatus.NOT_FOUND, "Group not found or management access denied")))
                .then();
    }

    public Flux<Map<String, Object>> members(String groupId) {
        return requireGroupOwner(groupId).thenMany(atlasRepository.query(
                "SELECT member_key,member_subject FROM atlas_group_member WHERE group_id=:id ORDER BY member_subject", Map.of("id", groupId)));
    }

    public Mono<Map<String, String>> addMember(String groupId, String subject) {
        String key = accessService.subjectKey(subject);
        return requireGroupOwner(groupId).then(atlasRepository.execute(
                        "MERGE INTO atlas_group_member (group_id,member_key,member_subject) KEY(group_id,member_key) VALUES (:id,:key,:subject)",
                        Map.of("id", groupId, "key", key, "subject", subject.trim())))
                .thenReturn(Map.of("status", "added"));
    }

    public Mono<Map<String, String>> removeMember(String groupId, String memberKey) {
        return requireGroupOwner(groupId).then(atlasRepository.execute(
                        "DELETE FROM atlas_group_member WHERE group_id=:id AND member_key=:key", Map.of("id", groupId, "key", memberKey)))
                .thenReturn(Map.of("status", "removed"));
    }

    public Flux<Map<String, Object>> grants(String type, String id) {
        return accessService.require(type, id, "OWNER").thenMany(atlasRepository.query(
                "SELECT id,grantee_type,grantee_label,permission FROM atlas_share WHERE resource_type=:type AND resource_id=:id ORDER BY grantee_label",
                Map.of("type", type, "id", id)));
    }

    public Mono<Map<String, String>> grant(String type, String id, GrantInput input) {
        String granteeType = input.granteeType() == null ? "" : input.granteeType();
        String permission = input.permission() == null ? "" : input.permission();
        accessService.validate(Set.of("USER", "GROUP", "ALL").contains(granteeType), "Choose a user, group, or all signed-in users");
        accessService.validate(Set.of("READ", "EDIT").contains(permission), "Choose Read or Edit access");
        accessService.validate(!permission.equals("EDIT") || Set.of("ENTITY", "SUGGESTION").contains(type),
                "Edit access applies to entities and suggestion review; other records are immutable");
        accessService.validate(!granteeType.equals("ALL") || permission.equals("READ"), "All signed-in users can only receive Read access");
        String grantee = granteeType.equals("ALL") ? "ALL" : input.grantee();
        accessService.validate(grantee != null && !grantee.isBlank() && grantee.length() <= 300, "Grantee is required");
        String key = granteeType.equals("USER") ? accessService.subjectKey(grantee) : grantee;
        Mono<String> label = granteeType.equals("GROUP")
                ? groups().filter(group -> group.get("id").equals(key)).next()
                    .switchIfEmpty(Mono.defer(() -> accessService.denied(HttpStatus.NOT_FOUND, "Choose a group you own or belong to")))
                    .map(group -> group.get("name").toString())
                : Mono.just(granteeType.equals("ALL") ? "All signed-in users" : grantee.trim());
        return accessService.require(type, id, "OWNER").then(label)
                .flatMap(granteeLabel -> atlasRepository.execute("MERGE INTO atlas_share "
                                + "(id,resource_type,resource_id,grantee_type,grantee_id,grantee_label,permission) "
                                + "KEY(resource_type,resource_id,grantee_type,grantee_id) VALUES (:share,:type,:id,:kind,:grantee,:label,:permission)",
                        Map.of("share", UUID.randomUUID().toString(), "type", type, "id", id, "kind", granteeType,
                                "grantee", key, "label", granteeLabel, "permission", permission)))
                .thenReturn(Map.of("status", "shared"));
    }

    public Mono<Map<String, String>> revoke(String type, String id, String shareId) {
        return accessService.require(type, id, "OWNER").then(atlasRepository.execute(
                        "DELETE FROM atlas_share WHERE id=:share AND resource_type=:type AND resource_id=:id",
                        Map.of("share", shareId, "type", type, "id", id)))
                .thenReturn(Map.of("status", "revoked"));
    }
}
