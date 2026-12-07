package com.sonam.atlas;

import com.sonam.atlas.entity.dto.AtlasRequests.EntityInput;
import com.sonam.atlas.sharing.service.AccessService;
import java.util.Map;
import java.util.List;
import java.util.Base64;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.ApplicationContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockOidcLogin;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.csrf;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.r2dbc.url=r2dbc:h2:mem:///workflow;DB_CLOSE_DELAY=-1",
        "atlas.security.owner-subject=test-owner"
})
@AutoConfigureWebTestClient
class ApplicationWorkflowTest {
    @Autowired
    private ApplicationContext applicationContext;
    private WebTestClient webTestClient;

    @BeforeEach
    void configureMockHttpSecurity() {
        webTestClient = WebTestClient.bindToApplicationContext(applicationContext)
                .apply(springSecurity())
                .configureClient()
                .baseUrl("http://127.0.0.1:8086")
                .defaultHeader("Host", "127.0.0.1:8086")
                .build();
    }

    @Test
    void servesTheUiAndPersistsAnEntityThroughTheConfiguredApplication() throws Exception {
        webTestClient = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("test-owner").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf()).mutate()
                .baseUrl("http://127.0.0.1:8086")
                .defaultHeader("Host", "127.0.0.1:8086")
                .build();

        webTestClient.get().uri("/")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_HTML)
                .expectBody(String.class)
                .value(html -> assertTrue(html.contains("Connection Atlas")));

        webTestClient.get().uri("/app.js")
                .exchange()
                .expectStatus().isOk();

        Map<?, ?> entity = webTestClient.post().uri("/api/entities")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new EntityInput("Workflow example", "ORGANIZATION", "Isolated integration test", "https://example.com", List.of("Recruiting agency")))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult().getResponseBody();
        assertNotNull(entity);
        assertNotNull(entity.get("id"));
        assertEquals(List.of("Recruiting agency"), entity.get("roles"));
        webTestClient.get().uri("/api/state")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.entities[?(@.id == '" + entity.get("id") + "')].roles[0]").isEqualTo("Recruiting agency");

        BufferedImage photo = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream photoBytes = new ByteArrayOutputStream();
        ImageIO.write(photo, "png", photoBytes);
        webTestClient.post().uri("/api/entities/" + entity.get("id") + "/photos")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("data", Base64.getEncoder().encodeToString(photoBytes.toByteArray())))
                .exchange().expectStatus().isOk();
        webTestClient.get().uri("/api/entities/" + entity.get("id") + "/photo")
                .exchange().expectStatus().isOk()
                .expectHeader().contentType(MediaType.IMAGE_PNG)
                .expectBody(byte[].class)
                .value(bytes -> assertTrue(bytes.length > 0));

        webTestClient.post().uri("/api/entities/" + entity.get("id") + "/assessments")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("values", Map.of(), "notes", "Private workflow note"))
                .exchange()
                .expectStatus().isCreated();

        webTestClient.get().uri("/api/entities/" + entity.get("id") + "/assessments")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].notes").isEqualTo("Private workflow note");
    }
    @Test
    void requiresLoginAndRecordAccessAndCsrfForMutations() {
        WebTestClient anonymous = webTestClient.mutate().baseUrl("http://127.0.0.1:8086")
                .defaultHeader("Host", "127.0.0.1:8086").build();
        anonymous.get().uri("/login.html").exchange().expectStatus().isOk();
        anonymous.get().uri("/api/state").exchange().expectStatus().isUnauthorized();
        anonymous.get().uri("/").exchange().expectStatus().is3xxRedirection();
        WebTestClient otherAccount = anonymous.mutateWith(mockOidcLogin().idToken(token -> token.subject("someone-else").issuer("https://free.openissuer.com/issuer")));
        otherAccount.get().uri("/api/state").exchange().expectStatus().isOk().expectBody().jsonPath("$.entities.length()").isEqualTo(0);
        otherAccount.get().uri("/api/entities/missing/photos").exchange().expectStatus().isNotFound();
        WebTestClient owner = anonymous.mutateWith(mockOidcLogin().idToken(token -> token.subject("test-owner").issuer("https://free.openissuer.com/issuer")));
        owner.get().uri("/api/state").exchange().expectStatus().isOk();
        owner.get().uri("/api/session").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.workspaceAllowed").isEqualTo(true);
        owner.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "CSRF blocked", "type", "PERSON"))
                .exchange().expectStatus().isForbidden();
        var csrfResponse = owner.get().uri("/api/csrf")
                .exchange().expectStatus().isOk().expectBody(Map.class).returnResult();
        Map<?, ?> csrfToken = csrfResponse.getResponseBody();
        assertNotNull(csrfToken);
        var sessionCookie = csrfResponse.getResponseCookies().getFirst("SESSION");
        assertNotNull(sessionCookie);
        owner.post().uri("/api/entities")
                .cookie("SESSION", sessionCookie.getValue())
                .header(csrfToken.get("header").toString(), csrfToken.get("token").toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "CSRF allowed", "type", "PERSON"))
                .exchange().expectStatus().isCreated();
    }

    @Test
    void enforcesGroupSharingThroughHttpRoutes() {
        WebTestClient creator = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("group-creator").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        WebTestClient member = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("group-member").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        creator.post().uri("/api/crawl").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("url", "https://127.0.0.1", "maxPages", 1, "maxDepth", 0))
                .exchange().expectStatus().isBadRequest();
        Map<?, ?> entity = creator.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Group example", "type", "PERSON", "owner", "group-member"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        assertNotNull(entity);
        String id = entity.get("id").toString();
        member.get().uri("/api/state").exchange().expectStatus().isOk().expectBody().jsonPath("$.entities.length()").isEqualTo(0);
        member.post().uri("/api/entities/" + id + "/edit").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Unauthorized", "type", "PERSON")).exchange().expectStatus().isNotFound();
        Map<?, ?> group = creator.post().uri("/api/groups").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Test team")).exchange().expectStatus().isCreated()
                .expectBody(Map.class).returnResult().getResponseBody();
        assertNotNull(group);
        String groupId = group.get("id").toString();
        creator.post().uri("/api/groups/" + groupId + "/members").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("subject", "group-member")).exchange().expectStatus().isOk();
        creator.post().uri("/api/shares/ENTITY/" + id).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("granteeType", "GROUP", "grantee", groupId, "permission", "EDIT"))
                .exchange().expectStatus().isOk();
        member.get().uri("/api/state").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.entities[0].can_edit").isEqualTo(true).jsonPath("$.entities[0].can_manage").isEqualTo(false);
        member.post().uri("/api/entities/" + id + "/edit").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Edited by group", "type", "PERSON")).exchange().expectStatus().isOk();
        member.get().uri("/api/shares/ENTITY/" + id).exchange().expectStatus().isNotFound();
        member.post().uri("/api/groups/" + groupId + "/members").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("subject", "uninvited")).exchange().expectStatus().isNotFound();
        String memberKey = AccessService.identityKey("https://free.openissuer.com/issuer", "group-member");
        creator.post().uri("/api/groups/" + groupId + "/members/" + memberKey + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of()).exchange().expectStatus().isOk();
        member.get().uri("/api/state").exchange().expectStatus().isOk().expectBody().jsonPath("$.entities.length()").isEqualTo(0);
        creator.get().uri("/api/state").exchange().expectStatus().isOk().expectBody().jsonPath("$.entities[0].name").isEqualTo("Edited by group");
    }

    @Test
    void connectionRemovalRouteOnlyAllowsTheCreator() {
        WebTestClient owner = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("link-owner").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        WebTestClient other = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("link-other").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        Map<?, ?> person = owner.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Recruiter", "type", "PERSON"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        Map<?, ?> company = owner.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Company", "type", "ORGANIZATION"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        Map<?, ?> link = owner.post().uri("/api/links").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("fromId", person.get("id"), "toId", company.get("id"), "relation", "WORKED_AT", "evidence", "Employment"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        String path = "/api/links/" + link.get("id") + "/remove";
        other.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isNotFound();
        owner.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isOk();
        owner.get().uri("/api/state").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.entities.length()").isEqualTo(2).jsonPath("$.links.length()").isEqualTo(0);
    }

    @Test
    void collectionRoutesEnforceOwnershipAndPreserveEntities() {
        WebTestClient owner = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("collection-owner").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        WebTestClient other = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("collection-other").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        Map<?, ?> entity = owner.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Recruiter", "type", "PERSON"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        Map<?, ?> collection = owner.post().uri("/api/collections").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Recruiters"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        String base = "/api/collections/" + collection.get("id");
        owner.post().uri(base + "/level").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("level", 0)).exchange().expectStatus().isOk();
        owner.get().uri("/api/collections").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$[0].map_level").isEqualTo(0);
        other.post().uri(base + "/level").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("level", 1)).exchange().expectStatus().isNotFound();
        String member = base + "/entities/" + entity.get("id");
        other.post().uri(member).contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isNotFound();
        owner.post().uri(member).contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isOk();
        owner.get().uri("/api/collections").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$[0].entity_ids[0]").isEqualTo(entity.get("id"));
        other.get().uri("/api/collections").exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
        owner.post().uri(base + "/rename").contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("name", "Contacts"))
                .exchange().expectStatus().isOk();
        owner.post().uri(member + "/remove").contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isOk();
        owner.post().uri(base + "/remove").contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of()).exchange().expectStatus().isOk();
        owner.get().uri("/api/state").exchange().expectStatus().isOk().expectBody().jsonPath("$.entities.length()").isEqualTo(1);
    }

    @Test
    void httpConnectionCanTargetACollectionAndDeletionRequiresRemovingTheLinkFirst() {
        WebTestClient owner = webTestClient.mutateWith(mockOidcLogin().idToken(token -> token.subject("collection-link-owner").issuer("https://free.openissuer.com/issuer")))
                .mutateWith(csrf());
        Map<?, ?> me = owner.post().uri("/api/entities").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Me", "type", "PERSON"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        Map<?, ?> parents = owner.post().uri("/api/collections").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Parents"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        Map<?, ?> link = owner.post().uri("/api/links").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("fromId", me.get("id"), "toCollectionId", parents.get("id"), "relation", "CHILD_OF", "evidence", "My parents"))
                .exchange().expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
        owner.get().uri("/api/state").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.links[0].to_collection_id").isEqualTo(parents.get("id"));
        owner.post().uri("/api/collections/" + parents.get("id") + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of()).exchange().expectStatus().isEqualTo(409);
        owner.post().uri("/api/links/" + link.get("id") + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of()).exchange().expectStatus().isOk();
        owner.post().uri("/api/collections/" + parents.get("id") + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of()).exchange().expectStatus().isOk();
    }

}
