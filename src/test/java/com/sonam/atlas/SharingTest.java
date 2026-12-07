package com.sonam.atlas;

import com.sonam.atlas.entity.dto.AtlasRequests.AssessmentInput;
import com.sonam.atlas.collection.service.CollectionService;
import com.sonam.atlas.entity.dto.AtlasRequests.EntityInput;
import com.sonam.atlas.entity.dto.AtlasRequests.LinkInput;
import com.sonam.atlas.entity.repository.AtlasRepository;
import com.sonam.atlas.entity.service.AtlasService;
import com.sonam.atlas.entity.service.PhotoService;
import com.sonam.atlas.sharing.dto.SharingRequests.GrantInput;
import com.sonam.atlas.sharing.service.AccessService;
import com.sonam.atlas.sharing.service.SharingService;
import io.r2dbc.spi.ConnectionFactories;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.connection.init.ResourceDatabasePopulator;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import static org.junit.jupiter.api.Assertions.*;

class SharingTest {
    private static final String ISSUER = "https://free.openissuer.com/issuer";
    private AtlasRepository atlasRepository;
    private TransactionalOperator transactionalOperator;
    private AccessService accessService;
    private AtlasService atlasService;
    private SharingService sharingService;
    private PhotoService photoService;

    @BeforeEach
    void setUp() {
        var connectionFactory = ConnectionFactories.get("r2dbc:h2:mem:///sharing_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).populate(connectionFactory).block();
        atlasRepository = new AtlasRepository(DatabaseClient.create(connectionFactory));
        transactionalOperator = TransactionalOperator.create(new R2dbcTransactionManager(connectionFactory));
        configureAccess("");
    }

    private void configureAccess(String legacyOwner) {
        accessService = new AccessService(atlasRepository, transactionalOperator, ISSUER, legacyOwner);
        atlasService = new AtlasService(atlasRepository, accessService, transactionalOperator);
        sharingService = new SharingService(atlasRepository, accessService);
        photoService = new PhotoService(atlasRepository, atlasService, transactionalOperator);
    }

    private Context account(String subject) {
        return account(subject, ISSUER);
    }

    private Context account(String subject, String issuer) {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var token = new OidcIdToken("test", Instant.now(), Instant.now().plusSeconds(300), Map.of("sub", subject, "iss", issuer));
        return ReactiveSecurityContextHolder.withAuthentication(new OAuth2AuthenticationToken(new DefaultOidcUser(authorities, token), authorities, "openissuer"));
    }

    private EntityInput entityInput(String name) {
        return new EntityInput(name, "PERSON", "Private description", "https://example.com", List.of("Recruiter"));
    }

    private String createEntity(String owner) {
        return atlasService.createEntity(entityInput("Profile")).contextWrite(account(owner)).block().get("id").toString();
    }

    private void share(String owner, String type, String id, String kind, String grantee, String permission) {
        sharingService.grant(type, id, new GrantInput(kind, grantee, permission)).contextWrite(account(owner)).block();
    }

    private void assertDenied(Mono<?> action, String subject) {
        var error = assertThrows(ResponseStatusException.class, () -> action.contextWrite(account(subject)).block());
        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    private String upload(String entityId, String owner) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return photoService.save(entityId, Base64.getEncoder().encodeToString(bytes.toByteArray()))
                .contextWrite(account(owner)).block().get("id");
    }

    @Test
    void accountsOnlySeeTheirOwnRecordsAndCannotSpoofTheIssuer() {
        String entityId = createEntity("alice");
        assertEquals(1L, atlasService.entities().count().contextWrite(account("alice")).block());
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
        assertDenied(atlasService.editEntity(entityId, entityInput("Changed")), "bob");
        assertDenied(atlasService.assess(entityId, new AssessmentInput(Map.of(), "unauthorized")), "bob");
        assertDenied(sharingService.grants("ENTITY", entityId).collectList(), "bob");
        assertThrows(ResponseStatusException.class, () -> atlasService.snapshot().contextWrite(account("alice", "https://other.example/issuer")).block());
        assertThrows(ResponseStatusException.class, () -> atlasService.snapshot().block());
    }

    @Test
    void readerCanSeePhotosButCannotEditThemOrChangeSharingAndRatingsRemainPrivate() throws Exception {
        String id = createEntity("alice");
        String photo = upload(id, "alice");
        atlasService.assess(id, new AssessmentInput(Map.of(), "Only Alice sees this")).contextWrite(account("alice")).block();
        assertDenied(photoService.load(id), "bob");
        assertDenied(photoService.loadPhoto(id, photo), "bob");
        share("alice", "ENTITY", id, "USER", "bob", "READ");
        assertTrue(photoService.load(id).contextWrite(account("bob")).block().length > 0);
        assertTrue(photoService.loadPhoto(id, photo).contextWrite(account("bob")).block().length > 0);
        assertEquals(0L, atlasService.assessments(id).count().contextWrite(account("bob")).block());
        var entity = atlasService.entities().contextWrite(account("bob")).blockFirst();
        assertEquals(false, entity.get("can_manage"));
        assertEquals(false, entity.get("can_edit"));
        assertDenied(atlasService.editEntity(id, entityInput("Changed")), "bob");
        assertDenied(photoService.cover(id, photo), "bob");
        assertDenied(photoService.remove(id, photo), "bob");
        assertDenied(photoService.save(id, "YQ=="), "bob");
        assertDenied(sharingService.grant("ENTITY", id, new GrantInput("ALL", "", "READ")), "bob");
        atlasService.assess(id, new AssessmentInput(Map.of(), "Bob's private notes")).contextWrite(account("bob")).block();
        assertEquals(1L, atlasService.assessments(id).count().contextWrite(account("alice")).block());
        assertEquals(1L, atlasService.assessments(id).count().contextWrite(account("bob")).block());
    }

    @Test
    void groupEditorsCanEditButOnlyOwnersManageAccessAndMembershipRevocationIsImmediate() throws Exception {
        String id = createEntity("alice");
        String group = sharingService.createGroup("Researchers").contextWrite(account("alice")).block().get("id");
        sharingService.addMember(group, "bob").contextWrite(account("alice")).block();
        share("alice", "ENTITY", id, "GROUP", group, "EDIT");
        atlasService.editEntity(id, entityInput("Edited by Bob")).contextWrite(account("bob")).block();
        assertEquals("Edited by Bob", atlasService.entities().contextWrite(account("alice")).blockFirst().get("name"));
        String photo = upload(id, "bob");
        assertTrue(photoService.loadPhoto(id, photo).contextWrite(account("bob")).block().length > 0);
        assertDenied(sharingService.addMember(group, "mallory"), "bob");
        assertDenied(sharingService.members(group).collectList(), "bob");
        assertDenied(sharingService.grant("ENTITY", id, new GrantInput("USER", "mallory", "READ")), "bob");
        sharingService.removeMember(group, AccessService.identityKey(ISSUER, "bob")).contextWrite(account("alice")).block();
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
        assertDenied(photoService.loadPhoto(id, photo), "bob");
        assertDenied(atlasService.editEntity(id, entityInput("After removal")), "bob");
    }

    @Test
    void revokingOneGrantPreservesOtherGrantsAndAllUsersSharingNeverAllowsEdits() {
        String id = createEntity("alice");
        share("alice", "ENTITY", id, "ALL", "", "READ");
        share("alice", "ENTITY", id, "USER", "bob", "EDIT");
        assertEquals(true, atlasService.entities().contextWrite(account("bob")).blockFirst().get("can_edit"));
        var grant = sharingService.grants("ENTITY", id).filter(row -> row.get("grantee_type").equals("USER"))
                .contextWrite(account("alice")).blockFirst();
        assertDenied(sharingService.revoke("ENTITY", id, grant.get("id").toString()), "bob");
        sharingService.revoke("ENTITY", id, grant.get("id").toString()).contextWrite(account("alice")).block();
        assertEquals(false, atlasService.entities().contextWrite(account("bob")).blockFirst().get("can_edit"));
        assertEquals(1L, atlasService.entities().count().contextWrite(account("carol")).block());
        assertThrows(ResponseStatusException.class, () -> sharingService.grant("ENTITY", id, new GrantInput("ALL", "", "EDIT")).contextWrite(account("alice")).block());
        grant = sharingService.grants("ENTITY", id).contextWrite(account("alice")).blockFirst();
        sharingService.revoke("ENTITY", id, grant.get("id").toString()).contextWrite(account("alice")).block();
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
    }

    @Test
    void sharedLinkRequiresBothEndpointsAndAssessmentsNeedExplicitSharing() {
        String first = createEntity("alice");
        String second = createEntity("alice");
        String link = atlasService.createLink(new LinkInput(first, second, "KNOWS", "", "Private connection", "", null))
                .contextWrite(account("alice")).block().get("id").toString();
        String assessment = atlasService.assess(first, new AssessmentInput(Map.of(), "Shared deliberately"))
                .contextWrite(account("alice")).block().get("id").toString();
        share("alice", "LINK", link, "ALL", "", "READ");
        share("alice", "ENTITY", first, "USER", "bob", "READ");
        assertEquals(0L, atlasService.links().count().contextWrite(account("bob")).block());
        assertEquals(0L, atlasService.assessments(first).count().contextWrite(account("bob")).block());
        share("alice", "ENTITY", second, "USER", "bob", "READ");
        share("alice", "ASSESSMENT", assessment, "USER", "bob", "READ");
        assertEquals(1L, atlasService.links().count().contextWrite(account("bob")).block());
        assertEquals("Shared deliberately", atlasService.assessments(first).contextWrite(account("bob")).blockFirst().get("notes"));
    }

    @Test
    void deletingAConnectionRequiresItsOwnerAndPreservesEntitiesAndOtherLinks() {
        String first = createEntity("alice");
        String second = createEntity("alice");
        String deleted = atlasService.createLink(new LinkInput(first, second, "WORKED_AT", "", "Employment", "", null))
                .contextWrite(account("alice")).block().get("id").toString();
        String retained = atlasService.createLink(new LinkInput(first, second, "MENTIONS", "", "Another connection", "", null))
                .contextWrite(account("alice")).block().get("id").toString();
        share("alice", "ENTITY", first, "USER", "bob", "READ");
        share("alice", "ENTITY", second, "USER", "bob", "READ");
        share("alice", "LINK", deleted, "USER", "bob", "READ");
        assertDenied(atlasService.deleteLink(deleted), "bob");
        atlasService.deleteLink(deleted).contextWrite(account("alice")).block();
        assertEquals(2L, atlasService.entities().count().contextWrite(account("alice")).block());
        assertEquals(retained, atlasService.links().contextWrite(account("alice")).blockFirst().get("id"));
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
        assertEquals(0L, atlasService.links().count().contextWrite(account("bob")).block());
        assertTrue(atlasRepository.query("SELECT * FROM atlas_share WHERE resource_type='LINK' AND resource_id=:id", Map.of("id", deleted))
                .collectList().block().isEmpty());
        assertTrue(atlasRepository.query("SELECT * FROM atlas_resource WHERE resource_type='LINK' AND resource_id=:id", Map.of("id", deleted))
                .collectList().block().isEmpty());
        assertDenied(atlasService.deleteLink(deleted), "alice");
        configureAccess("alice");
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
    }

    @Test
    void rejectsSelfEmploymentWithoutBanningOtherSelfReferences() {
        String id = createEntity("alice");
        assertThrows(ResponseStatusException.class, () -> atlasService.createLink(new LinkInput(id, id, "WORKED_AT", "", "Mistake", "", null))
                .contextWrite(account("alice")).block());
        assertEquals(0L, atlasService.links().count().contextWrite(account("alice")).block());
        atlasService.createLink(new LinkInput(id, id, "LINKS_TO", "", "Self-referencing document", "", null))
                .contextWrite(account("alice")).block();
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
    }

    @Test
    void collectionsArePersonalAndSupportMultipleMembershipsWithoutGrantingAccess() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String entity = createEntity("alice");
        String first = collectionService.create("Recruiters").contextWrite(account("alice")).block().get("id");
        String second = collectionService.create("People contacted").contextWrite(account("alice")).block().get("id");
        collectionService.addEntity(first, entity).contextWrite(account("alice")).block();
        collectionService.addEntity(first, entity).contextWrite(account("alice")).block();
        collectionService.addEntity(second, entity).contextWrite(account("alice")).block();
        var collections = collectionService.list().contextWrite(account("alice")).collectList().block();
        assertEquals(2, collections.size());
        collections.forEach(collection -> assertEquals(List.of(entity), collection.get("entity_ids")));
        assertTrue(collectionService.list().contextWrite(account("bob")).collectList().block().isEmpty());
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
        assertDenied(collectionService.addEntity(first, entity), "bob");
        assertDenied(collectionService.removeEntity(first, entity), "bob");
        assertDenied(collectionService.rename(first, "Stolen"), "bob");
        assertDenied(collectionService.delete(first), "bob");
        String bobs = collectionService.create("Recruiters").contextWrite(account("bob")).block().get("id");
        assertDenied(collectionService.addEntity(bobs, entity), "bob");
        collectionService.removeEntity(first, entity).contextWrite(account("alice")).block();
        assertEquals(List.of(entity), collectionService.list().filter(row -> row.get("id").equals(second))
                .contextWrite(account("alice")).blockFirst().get("entity_ids"));
    }

    @Test
    void sharedEntitiesCanBeOrganizedPersonallyAndDisappearAfterAccessRevocation() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String entity = createEntity("alice");
        share("alice", "ENTITY", entity, "USER", "bob", "READ");
        String collection = collectionService.create("My research").contextWrite(account("bob")).block().get("id");
        collectionService.addEntity(collection, entity).contextWrite(account("bob")).block();
        assertEquals(List.of(entity), collectionService.list().contextWrite(account("bob")).blockFirst().get("entity_ids"));
        assertEquals(0L, collectionService.list().count().contextWrite(account("alice")).block());
        var grant = sharingService.grants("ENTITY", entity).contextWrite(account("alice")).blockFirst();
        sharingService.revoke("ENTITY", entity, grant.get("id").toString()).contextWrite(account("alice")).block();
        assertEquals(List.of(), collectionService.list().contextWrite(account("bob")).blockFirst().get("entity_ids"));
        collectionService.removeEntity(collection, entity).contextWrite(account("bob")).block();
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
    }

    @Test
    void deletingOrRenamingCollectionsPreservesResearchAndChecksDuplicateNames() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String first = createEntity("alice");
        String second = createEntity("alice");
        atlasService.createLink(new LinkInput(first, second, "MENTIONS", "", "Evidence", "", null)).contextWrite(account("alice")).block();
        String collection = collectionService.create("Recruiters").contextWrite(account("alice")).block().get("id");
        collectionService.addEntity(collection, first).contextWrite(account("alice")).block();
        ResponseStatusException duplicate = assertThrows(ResponseStatusException.class,
                () -> collectionService.create(" recruiters ").contextWrite(account("alice")).block());
        assertEquals(HttpStatus.CONFLICT, duplicate.getStatusCode());
        assertThrows(ResponseStatusException.class, () -> collectionService.create(" ").contextWrite(account("alice")).block());
        collectionService.rename(collection, "Contacts").contextWrite(account("alice")).block();
        assertEquals("Contacts", collectionService.list().contextWrite(account("alice")).blockFirst().get("name"));
        String other = collectionService.create("Other").contextWrite(account("alice")).block().get("id");
        assertThrows(ResponseStatusException.class, () -> collectionService.rename(other, "contacts").contextWrite(account("alice")).block());
        collectionService.delete(collection).contextWrite(account("alice")).block();
        assertEquals(1L, collectionService.list().count().contextWrite(account("alice")).block());
        assertEquals(2L, atlasService.entities().count().contextWrite(account("alice")).block());
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
        assertEquals(0L, atlasRepository.query("SELECT * FROM atlas_collection_entity WHERE collection_id=:id", Map.of("id", collection)).count().block());
    }

    @Test
    void connectionsCanTargetAPersonalCollectionWithoutCreatingPerMemberLinks() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String me = createEntity("alice");
        String father = createEntity("alice");
        String mother = createEntity("alice");
        String parents = collectionService.create("Parents").contextWrite(account("alice")).block().get("id");
        collectionService.addEntity(parents, father).contextWrite(account("alice")).block();
        collectionService.addEntity(parents, mother).contextWrite(account("alice")).block();
        String link = atlasService.createLink(new LinkInput(me, "", "CHILD_OF", "", "My parents", "", parents))
                .contextWrite(account("alice")).block().get("id").toString();
        var saved = atlasService.links().contextWrite(account("alice")).blockFirst();
        assertEquals(parents, saved.get("to_collection_id"));
        assertNull(saved.get("to_id"));
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
        collectionService.removeEntity(parents, mother).contextWrite(account("alice")).block();
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
        assertEquals(List.of(father), collectionService.list().contextWrite(account("alice")).blockFirst().get("entity_ids"));
        var error = assertThrows(ResponseStatusException.class,
                () -> collectionService.delete(parents).contextWrite(account("alice")).block());
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        atlasService.deleteLink(link).contextWrite(account("alice")).block();
        collectionService.delete(parents).contextWrite(account("alice")).block();
        assertEquals(3L, atlasService.entities().count().contextWrite(account("alice")).block());
    }

    @Test
    void collectionConnectionsCannotExposeOtherUsersPrivateCollectionsEvenWhenLinkIsShared() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String me = createEntity("alice");
        String parents = collectionService.create("Private parents").contextWrite(account("alice")).block().get("id");
        String link = atlasService.createLink(new LinkInput(me, null, "CHILD_OF", "", "Note", "", parents))
                .contextWrite(account("alice")).block().get("id").toString();
        share("alice", "ENTITY", me, "USER", "bob", "READ");
        share("alice", "LINK", link, "USER", "bob", "READ");
        assertEquals(0L, atlasService.links().count().contextWrite(account("bob")).block());
        assertDenied(atlasService.createLink(new LinkInput(me, null, "CHILD_OF", "", "Note", "", parents)), "bob");
        assertDenied(atlasService.deleteLink(link), "bob");
    }

    @Test
    void linkTargetsAreExclusiveAndExistingEntityLinksStillWork() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String first = createEntity("alice");
        String second = createEntity("alice");
        String collection = collectionService.create("Parents").contextWrite(account("alice")).block().get("id");
        assertThrows(ResponseStatusException.class, () -> atlasService.createLink(new LinkInput(first, second, "CHILD_OF", "", "Note", "", collection))
                .contextWrite(account("alice")).block());
        assertThrows(ResponseStatusException.class, () -> atlasService.createLink(new LinkInput(first, "", "CHILD_OF", "", "Note", "", ""))
                .contextWrite(account("alice")).block());
        atlasService.createLink(new LinkInput(first, second, "KNOWS", "", "Existing evidence", "", null))
                .contextWrite(account("alice")).block();
        assertEquals(second, atlasService.links().contextWrite(account("alice")).blockFirst().get("to_id"));
        assertEquals("Existing evidence", atlasService.links().contextWrite(account("alice")).blockFirst().get("evidence"));
        assertEquals(1L, atlasService.links().count().contextWrite(account("alice")).block());
    }

    @Test
    void collectionLevelsAreOwnedValidatedAndCanReturnToAutomatic() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String parents = collectionService.create("Parents").contextWrite(account("alice")).block().get("id");
        assertNull(collectionService.list().contextWrite(account("alice")).blockFirst().get("map_level"));
        collectionService.updateLevel(parents, 0).contextWrite(account("alice")).block();
        assertEquals(0, ((Number) collectionService.list().contextWrite(account("alice")).blockFirst().get("map_level")).intValue());
        assertDenied(collectionService.updateLevel(parents, 1), "bob");
        assertThrows(ResponseStatusException.class, () -> collectionService.updateLevel(parents, 101).contextWrite(account("alice")).block());
        assertThrows(ResponseStatusException.class, () -> collectionService.updateLevel(parents, -101).contextWrite(account("alice")).block());
        collectionService.updateLevel(parents, -2).contextWrite(account("alice")).block();
        assertEquals(-2, ((Number) collectionService.list().contextWrite(account("alice")).blockFirst().get("map_level")).intValue());
        collectionService.updateLevel(parents, null).contextWrite(account("alice")).block();
        assertNull(collectionService.list().contextWrite(account("alice")).blockFirst().get("map_level"));
    }

    @Test
    void legacyRecordsRemainLockedWithoutConfiguredOwnerAndNeverChangeOwnersLater() {
        atlasRepository.execute("INSERT INTO atlas_entity (id,name,type,description,url,created_at) VALUES ('legacy','Old','PERSON','','','2026')", Map.of()).block();
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
        configureAccess("alice");
        assertEquals(1L, atlasService.entities().count().contextWrite(account("alice")).block());
        configureAccess("bob");
        assertEquals(0L, atlasService.entities().count().contextWrite(account("bob")).block());
        assertEquals(1L, atlasService.entities().count().contextWrite(account("alice")).block());
    }

    @Test
    void failedCreationDoesNotRollBackLegacyOwnershipMigration() {
        atlasRepository.execute("INSERT INTO atlas_entity (id,name,type,description,url,created_at) VALUES ('legacy','Old','PERSON','','','2026')", Map.of()).block();
        configureAccess("alice");
        assertThrows(RuntimeException.class, () -> accessService.create("ENTITY", "bad",
                atlasRepository.execute("INSERT INTO missing_table VALUES ('bad')", Map.of())).contextWrite(account("alice")).block());
        assertEquals(1L, atlasService.entities().count().contextWrite(account("alice")).block());
        assertTrue(atlasRepository.query("SELECT * FROM atlas_resource WHERE resource_id='bad'", Map.of()).collectList().block().isEmpty());
    }
}
