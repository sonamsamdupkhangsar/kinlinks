package com.sonam.atlas;

import com.sonam.atlas.entity.dto.AtlasRequests.AssessmentInput;
import com.sonam.atlas.sharing.service.AccessService;
import com.sonam.atlas.sharing.service.SharingService;
import com.sonam.atlas.web.SharingHandler;
import com.sonam.atlas.web.CollectionHandler;
import com.sonam.atlas.collection.service.CollectionService;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import reactor.util.context.Context;
import java.time.Instant;
import com.sonam.atlas.entity.dto.AtlasRequests.EntityInput;
import com.sonam.atlas.entity.dto.AtlasRequests.FieldInput;
import com.sonam.atlas.entity.repository.AtlasRepository;
import com.sonam.atlas.entity.service.AtlasService;
import com.sonam.atlas.entity.service.PhotoService;
import com.sonam.atlas.research.dto.ResearchRequests.ExtractInput;
import com.sonam.atlas.research.dto.ResearchRequests.ReviewInput;
import com.sonam.atlas.research.service.ResearchService;
import com.sonam.atlas.research.service.PageFetcher;
import com.sonam.atlas.research.service.CrawlService;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayList;
import java.net.URI;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import com.sonam.atlas.web.AtlasHandler;
import com.sonam.atlas.web.AtlasRouter;
import com.sonam.atlas.security.OpenIssuerClients;
import org.springframework.security.oauth2.client.web.server.DefaultServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.connection.init.ResourceDatabasePopulator;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;

class AtlasServiceTest {
    private ConnectionFactory connectionFactory;
    private AtlasRepository atlasRepository;
    private AtlasService atlasService;
    private AccessService accessService;
    private TransactionalOperator transactionalOperator;

    private Context ownerContext() {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var token = new OidcIdToken("test", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("sub", "test-owner", "iss", "https://free.openissuer.com/issuer"));
        return ReactiveSecurityContextHolder.withAuthentication(new OAuth2AuthenticationToken(
                new DefaultOidcUser(authorities, token), authorities, "openissuer"));
    }

    @BeforeEach
    void setUp() {
        connectionFactory = ConnectionFactories.get("r2dbc:h2:mem:///test_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).populate(connectionFactory).contextWrite(ownerContext()).block();
        atlasRepository = new AtlasRepository(DatabaseClient.create(connectionFactory));
        transactionalOperator = TransactionalOperator.create(new R2dbcTransactionManager(connectionFactory));
        accessService = new AccessService(atlasRepository, transactionalOperator, "https://free.openissuer.com/issuer", "test-owner");
        atlasService = new AtlasService(atlasRepository, accessService, transactionalOperator);
    }

    @Test
    void persistsCustomScoresAndRejectsInvalidScores() {
        String entityId = createEntity("Jane");
        String fieldId = atlasService.createField(new FieldInput("Helpful", "NUMBER", List.of(), 1.0, 5.0)).contextWrite(ownerContext()).block().get("id").toString();
        atlasService.assess(entityId, new AssessmentInput(Map.of(fieldId, 4), "Helpful explanation")).contextWrite(ownerContext()).block();
        Map<String, Object> assessment = atlasService.assessments(entityId).contextWrite(ownerContext()).blockFirst();
        assertEquals("Helpful explanation", assessment.get("notes"));
        assertEquals(4, ((Map<?, ?>) assessment.get("values")).get(fieldId));
        assertThrows(ResponseStatusException.class, () -> atlasService.assess(entityId, new AssessmentInput(Map.of(fieldId, 8), "")).contextWrite(ownerContext()).block());
        assertEquals(1, atlasService.assessments(entityId).count().contextWrite(ownerContext()).block());
    }

    @Test
    void validatesChoiceListsTagsAndUrls() {
        String entityId = createEntity("Place");
        String fieldId = atlasService.createField(new FieldInput("Traits", "TAGS", List.of("Helpful", "Responsive"), null, null)).contextWrite(ownerContext()).block().get("id").toString();
        assertThrows(ResponseStatusException.class, () -> atlasService.assess(entityId, new AssessmentInput(Map.of(fieldId, List.of("Invented")), "")).contextWrite(ownerContext()).block());
        atlasService.assess(entityId, new AssessmentInput(Map.of(fieldId, List.of("Helpful")), "")).contextWrite(ownerContext()).block();
        assertThrows(ResponseStatusException.class, () -> atlasService.createEntity(new EntityInput("X", "PERSON", "", "javascript:alert(1)", List.of())).contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> atlasService.assess(entityId, new AssessmentInput(Map.of("missing", 1), "")).contextWrite(ownerContext()).block());
    }

    @Test
    void storesAiSuggestionsWithoutPublishingAndRequiresExplicitIdentityReview() {
        String jane = createEntity("Jane");
        String acme = createEntity("Acme");
        ResearchService researchService = modelReturning("{\"relationships\":[{\"from\":\"Jane\",\"to\":\"Acme\",\"relation\":\"WORKED_AT\",\"occurred\":\"2021\",\"evidence\":\"Jane worked at Acme in 2021.\"}]}");
        List<Map<String, Object>> suggestions = researchService.extract(new ExtractInput("Jane worked at Acme in 2021.", "https://example.com")).contextWrite(ownerContext()).block();
        assertEquals(1, suggestions.size());
        assertEquals(0, atlasService.links().count().contextWrite(ownerContext()).block());
        String id = suggestions.getFirst().get("id").toString();
        assertThrows(ResponseStatusException.class, () -> researchService.review(id, new ReviewInput("accept", jane, "missing", null, null)).contextWrite(ownerContext()).block());
        assertEquals("PENDING", atlasService.suggestions().contextWrite(ownerContext()).blockFirst().get("status"));
        researchService.review(id, new ReviewInput("accept", jane, acme, null, null)).contextWrite(ownerContext()).block();
        assertEquals(1, atlasService.links().count().contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> researchService.review(id, new ReviewInput("accept", jane, acme, null, null)).contextWrite(ownerContext()).block());
        assertEquals(1, atlasService.links().count().contextWrite(ownerContext()).block());
    }

    @Test
    void selfEmploymentReviewIsRejectedAndTheSuggestionStaysPending() {
        String jane = createEntity("Jane");
        ResearchService researchService = modelReturning("{\"relationships\":[{\"from\":\"Jane\",\"to\":\"Acme\",\"relation\":\"WORKED_AT\",\"evidence\":\"Jane worked at Acme.\",\"occurred\":\"\"}]}");
        var suggestion = researchService.extract(new ExtractInput("Jane worked at Acme.", ""))
                .contextWrite(ownerContext()).block().getFirst();
        assertThrows(ResponseStatusException.class, () -> researchService.review(suggestion.get("id").toString(),
                new ReviewInput("accept", jane, jane, null, null)).contextWrite(ownerContext()).block());
        assertEquals("PENDING", atlasService.suggestions().contextWrite(ownerContext()).blockFirst().get("status"));
        assertEquals(0L, atlasService.links().count().contextWrite(ownerContext()).block());
    }

    @Test
    void rejectsUnsupportedEvidenceWithoutSavingAnyCandidates() {
        ResearchService researchService = modelReturning("{\"relationships\":[{\"from\":\"Jane\",\"to\":\"Acme\",\"relation\":\"WORKED_AT\",\"evidence\":\"Jane worked at Acme.\"}]}");
        assertThrows(ResponseStatusException.class, () -> researchService.extract(new ExtractInput("Jane attended a meeting.", "")).contextWrite(ownerContext()).block());
        assertEquals(0, atlasService.suggestions().count().contextWrite(ownerContext()).block());
    }

    @Test
    void requestsAnExplicitSchemaAndAcceptsAnEmptyRelationshipsObject() {
        List<Map<?, ?>> requests = new ArrayList<>();
        ResearchService researchService = modelReturningAttempts(List.of("{\"relationships\":[]}"), requests);
        assertTrue(researchService.extract(new ExtractInput("No relationships here.", ""))
                .contextWrite(ownerContext()).block().isEmpty());
        assertEquals(2, requests.size());
        Map<?, ?> schema = (Map<?, ?>) requests.getFirst().get("format");
        assertEquals("object", schema.get("type"));
        assertEquals(List.of("relationships"), schema.get("required"));
        Map<?, ?> relationships = (Map<?, ?>) ((Map<?, ?>) schema.get("properties")).get("relationships");
        assertEquals("array", relationships.get("type"));
        assertEquals(30, relationships.get("maxItems"));
        assertEquals(List.of("from", "to", "relation", "evidence", "occurred"), ((Map<?, ?>) relationships.get("items")).get("required"));
        assertEquals(0L, atlasService.suggestions().count().contextWrite(ownerContext()).block());
    }

    @Test
    void retriesAnInvalidShapeOnceAndPreservesOriginalMultilineProfileEvidence() {
        String source = "Casey Example\nThey/Them\n\n· 1st\n\nSenior Recruiter at Example Talent Group\n\nSample City, Example State";
        String modelQuote = "Casey Example They/Them · 1st Senior Recruiter at Example Talent Group";
        String content = atlasService.writeJson(Map.of("relationships", List.of(Map.of(
                "from", "Casey Example", "to", "Example Talent Group", "relation", "WORKED_AT", "occurred", "", "evidence", modelQuote))));
        List<Map<?, ?>> requests = new ArrayList<>();
        ResearchService researchService = modelReturningAttempts(List.of("[]", content), requests);
        var suggestions = researchService.extract(new ExtractInput(source, "https://example.com/profile"))
                .contextWrite(ownerContext()).block();
        assertEquals(2, requests.size());
        assertEquals(1, suggestions.size());
        String evidence = suggestions.getFirst().get("evidence").toString();
        assertEquals(source.substring(0, source.indexOf("\n\nSample City")), evidence);
        assertTrue(source.contains(evidence));
        assertEquals(1L, atlasService.suggestions().count().contextWrite(ownerContext()).block());
        assertEquals(0L, atlasService.links().count().contextWrite(ownerContext()).block());
    }

    @Test
    void rechecksAnEmptyProfileExtractionUsingAnExplicitWorkedExample() {
        String source = "Casey Example\nSenior Recruiter at Example Talent Group";
        String content = atlasService.writeJson(Map.of("relationships", List.of(Map.of("from", "Casey Example",
                "to", "Example Talent Group", "relation", "WORKED_AT", "occurred", "", "evidence", source))));
        List<Map<?, ?>> requests = new ArrayList<>();
        ResearchService researchService = modelReturningAttempts(List.of("{\"relationships\":[]}", content), requests);
        var suggestions = researchService.extract(new ExtractInput(source, "")).contextWrite(ownerContext()).block();
        assertEquals(2, requests.size());
        assertEquals(1, suggestions.size());
        List<?> messages = (List<?>) requests.getFirst().get("messages");
        assertEquals(4, messages.size());
        assertEquals("assistant", ((Map<?, ?>) messages.get(2)).get("role"));
        assertEquals(source, ((Map<?, ?>) messages.getLast()).get("content"));
        assertEquals("Casey Example", suggestions.getFirst().get("from_name"));
    }

    @Test
    void anEmptyThenMalformedResultDoesNotTriggerAThirdAttempt() {
        List<Map<?, ?>> requests = new ArrayList<>();
        ResearchService researchService = modelReturningAttempts(List.of("{\"relationships\":[]}", "[]"), requests);
        assertThrows(ResponseStatusException.class, () -> researchService.extract(new ExtractInput("Unrelated text.", ""))
                .contextWrite(ownerContext()).block());
        assertEquals(2, requests.size());
        assertEquals(0L, atlasService.suggestions().count().contextWrite(ownerContext()).block());
    }

    @Test
    void persistentMalformedOutputStopsAfterOneRetryWithoutSavingData() {
        for (String output : List.of("{\"name\":\"Jane\"}", "not JSON", "{\"relationships\":[{\"from\":1}]}")) {
            List<Map<?, ?>> requests = new ArrayList<>();
            ResearchService researchService = modelReturningAttempts(List.of(output), requests);
            ResponseStatusException error = assertThrows(ResponseStatusException.class,
                    () -> researchService.extract(new ExtractInput("Jane works at Acme.", ""))
                            .contextWrite(ownerContext()).block());
            assertEquals(HttpStatus.BAD_GATEWAY, error.getStatusCode());
            assertEquals(2, requests.size());
            assertEquals(0L, atlasService.suggestions().count().contextWrite(ownerContext()).block());
        }
    }

    @Test
    void whitespaceToleranceDoesNotAcceptInventedWordsOrMissingEntityNames() {
        String source = "Casey Example\nSenior Recruiter at Example Talent Group";
        for (String quote : List.of("Casey Example is a Senior Recruiter at Example Talent Group",
                "Senior Recruiter at Example Talent Group")) {
            String content = atlasService.writeJson(Map.of("relationships", List.of(Map.of("from", "Casey Example",
                    "to", "Example Talent Group", "relation", "WORKED_AT", "occurred", "", "evidence", quote))));
            List<Map<?, ?>> requests = new ArrayList<>();
            ResearchService researchService = modelReturningAttempts(List.of(content), requests);
            assertThrows(ResponseStatusException.class, () -> researchService.extract(new ExtractInput(source, ""))
                    .contextWrite(ownerContext()).block());
            assertEquals(1, requests.size());
            assertEquals(0L, atlasService.suggestions().count().contextWrite(ownerContext()).block());
        }
    }

    @Test
    void reportsUnavailableModelWithoutInventingData() {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.error(new IllegalStateException("offline")));
        ResearchService researchService = new ResearchService(atlasRepository, atlasService, accessService, transactionalOperator, builder, "http://127.0.0.1:11434", "test-model");
        assertEquals(false, researchService.health().contextWrite(ownerContext()).block().get("available"));
        assertThrows(ResponseStatusException.class, () -> researchService.extract(new ExtractInput("Jane worked at Acme.", "")).contextWrite(ownerContext()).block());
        assertEquals(0, atlasService.suggestions().count().contextWrite(ownerContext()).block());
    }

    @Test
    void functionalRoutesCreateEntitiesAndReturnValidationErrors() {
        ResearchService researchService = modelReturning("{\"relationships\":[]}");
        AtlasRouter atlasRouter = new AtlasRouter();
        WebTestClient webTestClient = WebTestClient.bindToRouterFunction(
                atlasRouter.routes(new AtlasHandler(atlasService, researchService, new PhotoService(atlasRepository, atlasService, transactionalOperator),
                        new CrawlService(new PageFetcher(), researchService, accessService)),
                        new SharingHandler(new SharingService(atlasRepository, accessService)),
                        new CollectionHandler(new CollectionService(atlasRepository, accessService, transactionalOperator)))
                        .filter((request, next) -> next.handle(request).contextWrite(ownerContext()))).build();
        webTestClient.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new EntityInput("Acme", "ORGANIZATION", "Example", "", List.of()))
                .exchange().expectStatus().isCreated().expectBody().jsonPath("$.name").isEqualTo("Acme");
        webTestClient.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new EntityInput("", "PERSON", "", "", List.of()))
                .exchange().expectStatus().isBadRequest();
        webTestClient.get().uri("/api/state").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.entities.length()").isEqualTo(1);
    }

    @Test
    void rejectsForeignOriginsAndNonJsonMutations() {
        AtlasRouter atlasRouter = new AtlasRouter();
        MockServerWebExchange foreign = MockServerWebExchange.from(MockServerHttpRequest.post("http://127.0.0.1:8086/api/entities")
                .header("Host", "127.0.0.1:8086").header("Origin", "https://attacker.example")
                .contentType(MediaType.APPLICATION_JSON));
        atlasRouter.localAccessFilter().filter(foreign, exchange -> Mono.error(new AssertionError("Should not reach handler"))).contextWrite(ownerContext()).block();
        assertEquals(HttpStatus.FORBIDDEN, foreign.getResponse().getStatusCode());
        MockServerWebExchange form = MockServerWebExchange.from(MockServerHttpRequest.post("http://127.0.0.1:8086/api/entities")
                .header("Host", "127.0.0.1:8086").contentType(MediaType.TEXT_PLAIN));
        atlasRouter.localAccessFilter().filter(form, exchange -> Mono.error(new AssertionError("Should not reach handler"))).contextWrite(ownerContext()).block();
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, form.getResponse().getStatusCode());
    }

    @Test
    void persistsCustomRolesAndProfileUrlAndNormalizesDuplicateRoles() {
        Map<String, Object> created = atlasService.createEntity(new EntityInput(
                "Himesh Nagi", "PERSON", "", "https://www.linkedin.com/in/example-recruiter/",
                List.of(" Recruiter ", "recruiter", "Founder"))).contextWrite(ownerContext()).block();
        assertEquals(List.of("Recruiter", "Founder"), created.get("roles"));
        Map<String, Object> saved = atlasService.entities().contextWrite(ownerContext()).blockFirst();
        assertEquals(List.of("Recruiter", "Founder"), saved.get("roles"));
        assertEquals("https://www.linkedin.com/in/example-recruiter/", saved.get("url"));
        assertFalse(saved.containsKey("roles_json"));
        assertThrows(ResponseStatusException.class, () -> atlasService.createEntity(new EntityInput(
                "Invalid", "PERSON", "", "", List.of(" "))).contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> atlasService.createEntity(new EntityInput(
                "Invalid", "PERSON", "", "", List.of("x".repeat(81)))).contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> atlasService.createEntity(new EntityInput(
                "Invalid", "PERSON", "", "", java.util.Collections.nCopies(21, "Recruiter"))).contextWrite(ownerContext()).block());
        assertEquals(1, atlasService.entities().count().contextWrite(ownerContext()).block());
    }

    @Test
    void omittedRolesRemainOptional() {
        Map<String, Object> saved = atlasService.createEntity(new EntityInput("Legacy request", "PERSON", "", "", null)).contextWrite(ownerContext()).block();
        assertEquals(List.of(), saved.get("roles"));
    }

    @Test
    void repeatableSchemaUpgradePreservesCollectionMembersAndMapLevel() {
        CollectionService collectionService = new CollectionService(atlasRepository, accessService, transactionalOperator);
        String entity = createEntity("Person");
        String collection = collectionService.create("Parents").contextWrite(ownerContext()).block().get("id");
        collectionService.addEntity(collection, entity).contextWrite(ownerContext()).block();
        collectionService.updateLevel(collection, 1).contextWrite(ownerContext()).block();
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).populate(connectionFactory).block();
        Map<String, Object> saved = collectionService.list().contextWrite(ownerContext()).blockFirst();
        assertEquals(List.of(entity), saved.get("entity_ids"));
        assertEquals(1, ((Number) saved.get("map_level")).intValue());
    }

    @Test
    void upgradesAnExistingEntityConnectionWithoutLosingItsTargetOrEvidence() {
        ConnectionFactory legacyFactory = ConnectionFactories.get("r2dbc:h2:mem:///legacy_links_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        DatabaseClient databaseClient = DatabaseClient.create(legacyFactory);
        databaseClient.sql("CREATE TABLE atlas_entity (id VARCHAR(36) PRIMARY KEY,name VARCHAR(200) NOT NULL,type VARCHAR(40) NOT NULL,description VARCHAR(4000) NOT NULL,url VARCHAR(2000) NOT NULL,created_at VARCHAR(50) NOT NULL)")
                .fetch().rowsUpdated().block();
        databaseClient.sql("CREATE TABLE atlas_link (id VARCHAR(36) PRIMARY KEY,from_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id),to_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id),relation VARCHAR(100) NOT NULL,source_url VARCHAR(2000) NOT NULL,evidence VARCHAR(8000) NOT NULL,occurred VARCHAR(100) NOT NULL,created_at VARCHAR(50) NOT NULL)")
                .fetch().rowsUpdated().block();
        databaseClient.sql("INSERT INTO atlas_entity VALUES ('first','First','PERSON','','','2026'),('second','Second','PERSON','','','2026')")
                .fetch().rowsUpdated().block();
        databaseClient.sql("INSERT INTO atlas_link VALUES ('link','first','second','KNOWS','','Original evidence','','2026')")
                .fetch().rowsUpdated().block();
        ResourceDatabasePopulator migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.populate(legacyFactory).block();
        migration.populate(legacyFactory).block();
        Map<String, Object> preserved = new AtlasRepository(databaseClient).query("SELECT * FROM atlas_link WHERE id='link'", Map.of()).blockFirst();
        assertEquals("second", preserved.get("to_id"));
        assertEquals("Original evidence", preserved.get("evidence"));
        assertNull(preserved.get("to_collection_id"));
    }

    @Test
    void upgradesLegacyEntityTableWithoutLosingDataAndCanRunTwice() {
        ConnectionFactory connectionFactory = ConnectionFactories.get("r2dbc:h2:mem:///migration_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        DatabaseClient databaseClient = DatabaseClient.create(connectionFactory);
        databaseClient.sql("CREATE TABLE atlas_entity (id VARCHAR(36) PRIMARY KEY, name VARCHAR(200) NOT NULL, "
                + "type VARCHAR(40) NOT NULL, description VARCHAR(4000) NOT NULL, url VARCHAR(2000) NOT NULL, created_at VARCHAR(50) NOT NULL)")
                .fetch().rowsUpdated().contextWrite(ownerContext()).block();
        databaseClient.sql("INSERT INTO atlas_entity VALUES ('legacy','Existing person','PERSON','Existing description','','2026')")
                .fetch().rowsUpdated().contextWrite(ownerContext()).block();
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        populator.populate(connectionFactory).contextWrite(ownerContext()).block();
        populator.populate(connectionFactory).contextWrite(ownerContext()).block();
        AtlasService migratedService = new AtlasService(new AtlasRepository(databaseClient), new AccessService(new AtlasRepository(databaseClient),
                TransactionalOperator.create(new R2dbcTransactionManager(connectionFactory)), "https://free.openissuer.com/issuer", "test-owner"),
                TransactionalOperator.create(new R2dbcTransactionManager(connectionFactory)));
        Map<String, Object> preserved = migratedService.entities().contextWrite(ownerContext()).blockFirst();
        assertEquals("Existing person", preserved.get("name"));
        assertEquals("Existing description", preserved.get("description"));
        assertEquals(List.of(), preserved.get("roles"));
    }

    @Test
    void savesReplacesAndRemovesEntityPhotosWithoutChangingEntityData() throws Exception {
        String id = createEntity("Photo example");
        PhotoService photoService = new PhotoService(atlasRepository, atlasService, transactionalOperator);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        String data = Base64.getEncoder().encodeToString(bytes.toByteArray());
        String first = photoService.save(id, data).contextWrite(ownerContext()).block().get("id");
        assertNotNull(atlasService.entities().contextWrite(ownerContext()).blockFirst().get("photo_version"));
        byte[] stored = photoService.load(id).contextWrite(ownerContext()).block();
        assertNotNull(ImageIO.read(new ByteArrayInputStream(stored)));
        String replacement = photoService.save(id, data).contextWrite(ownerContext()).block().get("id");
        assertNotEquals(first, replacement);
        assertEquals(2, photoService.list(id).count().contextWrite(ownerContext()).block());
        photoService.cover(id, replacement).contextWrite(ownerContext()).block();
        photoService.remove(id, replacement).contextWrite(ownerContext()).block();
        assertEquals(first, atlasService.entities().contextWrite(ownerContext()).blockFirst().get("photo_version"));
        photoService.remove(id, first).contextWrite(ownerContext()).block();
        assertNull(atlasService.entities().contextWrite(ownerContext()).blockFirst().get("photo_version"));
        assertThrows(ResponseStatusException.class, () -> photoService.load(id).contextWrite(ownerContext()).block());
        assertEquals("Photo example", atlasService.entities().contextWrite(ownerContext()).blockFirst().get("name"));
    }

    @Test
    void rejectsNonImagesOversizedPhotosAndUnknownEntities() {
        String id = createEntity("Photo validation");
        PhotoService photoService = new PhotoService(atlasRepository, atlasService, transactionalOperator);
        assertThrows(ResponseStatusException.class, () -> photoService.save(id, "not base64!").contextWrite(ownerContext()).block());
        String svg = Base64.getEncoder().encodeToString("<svg xmlns='http://www.w3.org/2000/svg'></svg>".getBytes(StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class, () -> photoService.save(id, svg).contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> photoService.save(id, "a".repeat(699053)).contextWrite(ownerContext()).block());
        assertThrows(ResponseStatusException.class, () -> photoService.save("missing", "").contextWrite(ownerContext()).block());
    }

    @Test
    void migratesLegacyPhotoOnceAndDoesNotResurrectRemovedPhotos() throws Exception {
        String id = createEntity("Legacy portrait");
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        atlasRepository.execute("INSERT INTO atlas_photo VALUES (:id,:bytes,:version)",
                Map.of("id", id, "bytes", bytes.toByteArray(), "version", "legacy-photo")).contextWrite(ownerContext()).block();
        ResourceDatabasePopulator migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.populate(connectionFactory).contextWrite(ownerContext()).block();
        migration.populate(connectionFactory).contextWrite(ownerContext()).block();
        PhotoService photoService = new PhotoService(atlasRepository, atlasService, transactionalOperator);
        assertEquals(1, photoService.list(id).count().contextWrite(ownerContext()).block());
        assertNotNull(photoService.load(id).contextWrite(ownerContext()).block());
        photoService.remove(id, "legacy-photo").contextWrite(ownerContext()).block();
        migration.populate(connectionFactory).contextWrite(ownerContext()).block();
        assertEquals(0, photoService.list(id).count().contextWrite(ownerContext()).block());
    }

    @Test
    void loadsMatchingOidcDiscoveryAndGeneratesPkceWithoutExposingClientSecret() {
        Map<String, String> discovery = Map.of("issuer", "https://free.openissuer.com",
                "authorization_endpoint", "https://free.openissuer.com/oauth2/authorize",
                "token_endpoint", "https://free.openissuer.com/oauth2/token",
                "jwks_uri", "https://free.openissuer.com/oauth2/jwks",
                "userinfo_endpoint", "https://free.openissuer.com/userinfo");
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                .header("Content-Type", "application/json").body(atlasService.writeJson(discovery)).build()));
        OpenIssuerClients clients = new OpenIssuerClients(builder, "https://free.openissuer.com", "example-client", "test-only-secret");
        assertEquals("client_secret_basic", clients.findByRegistrationId("openissuer").contextWrite(ownerContext()).block().getClientAuthenticationMethod().getValue());
        DefaultServerOAuth2AuthorizationRequestResolver resolver = new DefaultServerOAuth2AuthorizationRequestResolver(clients);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("http://127.0.0.1:8086/oauth2/authorization/openissuer"));
        var request = resolver.resolve(exchange).contextWrite(ownerContext()).block();
        assertNotNull(request);
        assertEquals("S256", request.getAdditionalParameters().get("code_challenge_method"));
        assertNotNull(request.getAdditionalParameters().get("code_challenge"));
        assertFalse(request.getAuthorizationRequestUri().contains("test-only-secret"));
        OpenIssuerClients wrongIssuer = new OpenIssuerClients(builder, "https://other.example", "example-client", "test-only-secret");
        assertThrows(IllegalStateException.class, () -> wrongIssuer.findByRegistrationId("openissuer").contextWrite(ownerContext()).block());
    }

    private String createEntity(String name) {
        return atlasService.createEntity(new EntityInput(name, "PERSON", "", "", List.of())).contextWrite(ownerContext()).block().get("id").toString();
    }

    private ResearchService modelReturningAttempts(List<String> outputs, List<Map<?, ?>> requests) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
            MockClientHttpRequest mockRequest = new MockClientHttpRequest(HttpMethod.POST, URI.create("http://127.0.0.1:11434/api/chat"));
            return request.writeTo(mockRequest, ExchangeStrategies.withDefaults())
                    .then(Mono.defer(mockRequest::getBodyAsString))
                    .map(body -> {
                        int attempt = requests.size();
                        requests.add((Map<?, ?>) atlasService.readJson(body));
                        String content = outputs.get(Math.min(attempt, outputs.size() - 1));
                        return ClientResponse.create(HttpStatus.OK)
                                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                                .body(atlasService.writeJson(Map.of("message", Map.of("content", content))))
                                .build();
                    });
        });
        return new ResearchService(atlasRepository, atlasService, accessService, transactionalOperator, builder, "http://127.0.0.1:11434", "test-model");
    }

    private ResearchService modelReturning(String content) {
        String envelope = atlasService.writeJson(Map.of("message", Map.of("content", content)));
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .body(envelope)
                .build()));
        return new ResearchService(atlasRepository, atlasService, accessService, transactionalOperator, builder, "http://127.0.0.1:11434", "test-model");
    }
}
