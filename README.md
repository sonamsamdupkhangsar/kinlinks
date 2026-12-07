# KinLinks

A local relationship notebook with per-record ownership and sharing built with Java 25 and Spring Boot WebFlux. Functional routes delegate to reactive services. R2DBC H2 stores entities, links, configurable assessment fields, assessment history, and AI suggestions in `./data/atlas`.

## Run with OpenIssuer login

Requires JDK 25 and initial access to Gradle/Maven dependency repositories. Stop the old running app first; do not run two instances against the same data directory.

In zsh, set the secret without putting it in command history:

```zsh
cd ~/Documents/github/connection-atlas
read -s 'OPENISSUER_CLIENT_SECRET?OpenIssuer client secret: '
export OPENISSUER_CLIENT_SECRET
export OPENISSUER_ISSUER='https://free.openissuer.com/issuer'
export OPENISSUER_CLIENT_ID='5e7f94e8-f382-4be5-9a59-dbefd8c519f4-connection-atlas'
./gradlew bootRun
```

Open **http://127.0.0.1:8086**. The registered redirect must be exactly `http://127.0.0.1:8086/login/oauth2/code/openissuer`. Configure `client_secret_basic`, grant `authorization_code`, scopes `openid profile email`, and require PKCE. Refresh tokens are not needed for the initial login-only implementation. If you change `ATLAS_PORT`, also register the matching redirect.

All accounts from the configured issuer can sign in. New records are private to their creator. To claim data created before per-record ownership was added, copy your **Subject** from Account, stop the app, and set the migration owner in the same terminal before restarting:

```zsh
export ATLAS_OWNER_SUBJECT='your-subject-from-the-account-page'
./gradlew bootRun
```

Existing records without ownership are assigned to this configured subject on first authenticated access. Without this setting they stay inaccessible. Changing the setting later never transfers an already-owned record. The setting is now only for legacy migration, not an account allowlist. Ownership uses the configured issuer plus the exact OIDC subject, not the OAuth client ID or a caller-supplied owner. Your provider currently uses an email-shaped subject; copy the exact value shown on Account. Your existing data stays in `./data/atlas`.

The configured issuer is verified against discovery metadata. Client discovery happens on login and must be reachable; login failures remain denied. Client secrets, authorization codes, access tokens, and ID tokens are not returned by the session API. Login is not yet verified live against your registration in this environment. Sessions expire after 30 minutes of inactivity. Account / Sign out clears the application session; it does not sign you out of OpenIssuer itself. Restarting loses in-memory sessions and requires sign-in again.

Run tests separately with `./gradlew test`; the integration tests use isolated in-memory databases and simulated OIDC identities, with no real credentials.

For local AI extraction, start Ollama separately and pull your chosen model:

```bash
ollama serve
# In another terminal, if not already installed:
ollama pull llama3.1:8b
```

`OLLAMA_BASE_URL` defaults to `http://127.0.0.1:11434`; `OLLAMA_MODEL` defaults to `llama3.1:8b`. Model hardware requirements vary. An unreachable model is reported as an error; no example or fabricated output is substituted. Setting a remote endpoint sends source text to that endpoint.

## Using the MVP

1. Add two or more entities in Explore. Supported types: person, organization, place, event, profile, document, and other. Names are not unique identifiers; distinct people can have the same name. Add optional custom roles (for example, Recruiter or Founder) separated by commas, plus a LinkedIn or other public profile URL. Roles appear in the entity list and details and are included in entity search. Each entity supports up to 20 role labels of 80 characters each; case-insensitive duplicates are combined. These are descriptive labels, not permission roles.
2. Add a connection with a typed relationship, evidence or a personal relationship note, an optional source URL, and an optional occurrence date. Click its relationship button to inspect the evidence. The connection creator can choose **Delete connection** and confirm removal; both entities and other connections remain. Sharing grants for the deleted connection are removed transactionally. A WORKED_AT connection cannot use the same entity for both endpoints.
3. Create fields in Assessment fields: numeric range, single choice, multiple tags, yes/no, or free text. Customize the label and available choices. Fields currently apply across entity types.
4. Select an entity and save a private assessment. Previous entries remain in history; missing values mean not rated, not zero. No overall reputation score is computed.
5. In AI extraction, import a bounded public website or paste text. In the pasted-text form, the optional source URL is citation metadata only. Ollama proposes explicit relationships. Java validates exact evidence passages, entity names, allowed predicates, and date text.
6. In Review suggestions, map each extracted name to an existing entity or select a type to create a new entity. Accept or reject. New entities and the accepted graph link commit transactionally; failed acceptance leaves the suggestion pending. A suggestion cannot be accepted twice.

The map shows all accessible entities in the selected collection, including entities without connections. Selecting an entity highlights it and opens details without narrowing the map. Entities with identical collection memberships share a bubble; more memberships place them on a higher level. Larger maps scroll in both directions. The connection list remains the accessible authoritative view. The graph has no path search, drag, or zoom yet.

## Architecture

- `web/AtlasRouter` — functional WebFlux routes and local-origin protection.
- `web/AtlasHandler` — reactive request/response adaptation.
- `entity/service/AtlasService` — entity, assessment, and link validation.
- `entity/repository/AtlasRepository` — parameterized R2DBC statements.
- `research/service/ResearchService` — nonblocking WebClient calls, quote validation, and transactional review.
- `research/service/CrawlService`, `PageFetcher`, `CrawlPolicy` — bounded public HTML traversal, robots rules, source extraction.
- `research/network/PublicAddressResolverGroup` — validates actual connection addresses.
- `static/` — same-origin browser interface, no third-party CDN dependencies.
- `schema.sql` — initial durable database schema.

There are no blocking JDBC calls, `.block()` calls in production, or model-generated executable database queries. Model calls have a 120-second timeout. Ollama is not granted browsing or database tools.

## Scope and next steps

This is an executable MVP foundation, not the entire design proposal. It deliberately uses embedded reactive H2 to run without PostgreSQL or Neo4j installation. The initial relationship graph is assembled from stored links. The larger design's Neo4j projection and PostgreSQL/outbox are **not implemented**.

Also not implemented yet: Facebook/social APIs, cross-site crawling, automatic profile enrichment, Wikidata imports, file/PDF ingestion, identity merge/unmerge, configurable templates by entity type, editing/deleting fields, entity deletion, timeline/path search, export, remote deployment, and a general versioned migration framework. No accounts or people were researched or crawled to create this application.

Bound to loopback; not a publicly hosted service. Origins must match the request host, mutations require JSON, and source text is rendered as text. OpenIssuer OIDC login is required; each record is filtered by ownership and sharing grants on the server, including direct photo requests. Session-based CSRF protection is enabled for writes; browser API calls obtain a session token from `/api/csrf`. Public login/account pages contain no workspace data. Do not expose this local server to other machines without configuring HTTPS and deployment-specific host controls. Back up the stopped application's entire `data` directory; sensitive notes are not encrypted at rest by this app.

The roles upgrade runs an additive, repeatable `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` on startup; existing entities keep their data and receive an empty role list. Restart the application after upgrading, then refresh the browser. Other schema changes need explicit migrations before use with important data. Never delete `data` merely to resolve a startup error.

## Validation

The sixteen integration tests use real in-memory R2DBC H2 transactions and simulated Ollama HTTP responses. They cover score bounds, custom choices, unsafe URL rejection, evidence rejection, model outages, explicit identity selection, review rollback, and duplicate acceptance. They also cover functional HTTP routes and foreign-origin/non-JSON mutation rejection. They do not validate a real model's extraction accuracy or social-platform access.

Validation in the build environment: Java compilation, sixteen tests through a direct JUnit Platform runner using locally cached dependencies, JavaScript syntax, and a Spring Boot non-web application-context smoke check passed. The normal Gradle task could not start because its file-lock listener requires a sandbox-restricted socket. Browser rendering and a live Ollama request remain unverified.

Roles validation includes create/read API coverage, optional roles, duplicate normalization, role size limits, and a legacy-schema migration run twice without losing existing entity data. The running user database was not modified or deleted during verification.

## Entity photo galleries

Select multiple JPEG or PNG files when creating an entity or use **Add photos** from its details. There is no fixed count limit; available local disk space is the practical limit. Uploads are sequential and failures are reported per file, keeping successful uploads. The first photo becomes the cover. Each gallery item can be opened, selected as the cover, or individually removed. Removing a cover chooses another remaining photo; removing the last photo clears the portrait without deleting the entity.

Original files may be up to 5 MB each. The browser resizes each to at most 1024 pixels and sends a JPEG of at most 512 KiB. The server verifies and re-encodes images as PNG, discarding original metadata, on bounded-elastic workers rather than the reactive event loop. Invalid formats and excessive dimensions are rejected. Photos are not analyzed by AI.

Photo bytes are stored in a separate local H2 gallery table, not returned in graph snapshots. Back up the stopped application's complete data directory. Restarting migrates any old single photo into the new gallery and cover selection, then removes the migrated legacy copy. Migration is repeatable, preserves existing entity data, and does not resurrect removed images. Do not downgrade to the old app version against the upgraded database.

## Verification scope

Tests include photo upload/read, append, cover selection, individual removal, legacy migration, validation, anonymous denial and cross-account isolation, authenticated API workflow, CSRF enforcement, OIDC issuer validation, and PKCE generation. They use mocked HTTP/provider responses and real reactive H2 persistence. Additional tests cover private defaults, user/group sharing, read versus edit enforcement, unauthorized sharing and membership changes, revocation, links with private endpoints, private assessments, migration ownership, and the complete group-sharing HTTP workflow. Browser interactions, live provider sign-in, and a live Ollama extraction remain to be verified on the running machine. The normal Gradle task was sandbox-blocked; compilation and tests ran directly with locally cached dependencies.

## Ownership and sharing

- Entities, assessment fields, links, assessments, and AI suggestions belong to the account that creates them. They start private. Other signed-in accounts see only their own records and records explicitly shared with them.
- Open an entity and choose **Sharing** to grant a named user or group Read or Edit access, or grant all signed-in users Read access. This never grants anonymous internet access. Only the record creator can manage or revoke grants.
- **Sharing groups** lets you create groups and add/remove members using their exact OpenIssuer subject. Group creators manage membership and implicitly belong to their groups; members cannot manage membership. No invitations or emails are sent. Use a group's grant only when you trust its creator to manage membership.
- Entity editors can change its name, type, description, roles, URL, and photos. They cannot transfer ownership or change sharing. Photos inherit entity access. Suggestion editors can accept/reject pending suggestions; accepted links are private to the person who accepts them. Fields, saved assessments, and documented links remain immutable and offer Read sharing.
- Each connection also requires Read access to both endpoint entities. Share both entities and the connection when you want another account to see it. Sharing an entity does not automatically share its connections, assessments, fields, or AI suggestions. Those items have their own **Sharing** controls. Sharing an assessment includes its values and notes; field definitions can be shared separately to show their names.
- Removing a member or grant affects subsequent requests. Another direct grant, group membership, or all-users grant may still provide access. Information already viewed/downloaded cannot be recalled.
- API responses are marked `no-store`. Permissions are checked from the database without a permission cache. The MVP filters individual records before returning them; large datasets will need SQL pagination and batched permission queries.

Ownership/grants and group tables are added alongside existing tables. Record creation and ownership insertion are transactional. Migration does not delete existing content. Back up the stopped application's `data` directory before upgrading.

## Public website import

In **AI extraction**, enter a public HTTPS starting URL, choose 1–5 pages and link depth 0–2, and select **Fetch pages and extract suggestions**. Run Ollama with your configured model first. The crawler checks `/robots.txt`, follows only the exact starting hostname, waits at least one second between page visits, follows at most three redirects per page, and caps each response at 1 MiB. Depth 0 fetches just the starting page; depth 1 includes its links. There is one additional robots request outside the page limit. Failed/skipped pages appear in the report; successful earlier suggestions remain saved.

Review suggestions to choose an existing identity or explicitly create a new person/organization/other entity for each endpoint. Accepting is transactional: the new entities, sourced connection, and review status commit together. New entities receive the quoted names and the type you select; descriptions, roles, photos, and profile enrichment are not guessed. The connection retains the source URL and exact evidence. Different entities with equal names are not automatically merged. All new records remain private to the acting user.

This is a bounded public HTML importer, not a social-platform account crawler or a complete social graph. It has no login cookies, browser scripting, CAPTCHA bypass, or ability to enumerate hidden connections. It discovers same-site links in page content, including profile/member links, but links alone do not establish interpersonal relationships. Navigation/footer/forms/scripts are excluded from analyzed text; `nofollow` links and page `noindex`/`nofollow` directives are respected. Query-string links and common non-HTML files are excluded from traversal, although a starting URL may include a query. External profile URLs are not traversed in this version. No-index pages are skipped; robots fetch failures and redirects stop the crawl conservatively. The first 24,000 visible text characters per page are sent to the model, and truncation is shown.

The crawler has a separate HTTP client with no user session credentials. It accepts standard HTTPS hostnames only. A custom Netty resolver validates the actual resolved socket addresses, including every answer in mixed DNS responses, before connection. Local/private/link-local/special-use addresses are rejected; redirects are checked again against the same-site boundary and robots policy. Timeouts and response limits apply to robots and page fetches. Connections are not pooled across page requests. See [Reactor Netty resolver API](https://projectreactor.io/docs/netty/release/api/reactor/netty/http/HttpResources.html) and [jsoup](https://jsoup.org/download).

Tests use simulated pages, model responses, DNS answers, and isolated databases. The configured parser dependency is jsoup 1.24.1; network restrictions prevented downloading it in this workspace, so manual compilation/tests used the locally cached 1.16.1 parser for the compatible APIs exercised here. The exact configured dependency build, live HTTPS crawling, live Ollama extraction, and browser workflow still need validation on the running machine. Tests also cover private-address DNS rejection, bounded traversal, robots rules, redirects, access isolation, new-entity acceptance, and transaction rollback.

Extraction requests use Ollama's JSON-schema `format` to require an object containing a `relationships` array and typed relationship fields. Empty or malformed model output triggers one recheck before returning a model-output error; unsupported evidence is never saved. Each attempt has a 120-second timeout, so a recheck may take up to four minutes total per page. A worked profile-header example is included in the model conversation, but only evidence found in the actual input can be saved. If both attempts return empty, the UI retains the source and explains that no suggestions were found; this is not proof that the source contains no relationships. Evidence may differ in whitespace only; Atlas saves the matched original source passage and still requires both names and any extracted date to occur in it. See [Ollama structured outputs](https://docs.ollama.com/capabilities/structured-outputs).

Pasted-text extraction displays progress with elapsed time beside its button. Results and errors remain visible there; successful nonempty results open and scroll to Review suggestions. Empty results retain the input. If saving succeeds but the view refresh fails, the message says that suggestions were saved. Run the focused UI behavior checks with `node --test src/test/js/extraction-ui.test.cjs` (five checks covering progress, empty results, success, request failure, and refresh failure). These checks simulate the DOM and requests; live browser verification remains necessary.

## Personal entity collections

Create collections under **Collections**, for example Recruiters, Companies hiring, or People contacted. Select an entity in Explore, check one or more entries under **My collections**, then select **Save collections**. Every entity type is supported, and one entity can belong to multiple collections. You can organize shared entities that you can read; this is personal organization and does not require editing the shared entity itself. New entities start outside collections.

The Explore **Collection** filter narrows the entity list and graph to collection members, showing connections whose two endpoints are both in that view. Each endpoint in **Add connection** has its own collection filter. **Review suggestions** likewise has independent collection filters for subject and object identities. Filters apply to existing entities; explicitly creating a new entity while accepting a suggestion does not automatically add it to a collection. Select All entities to include entities outside collections.

Collections are private to their creator and separate from sharing groups. Membership never changes entity ownership, read/edit access, roles, assessments, or sharing grants. A collection returns only members the caller can currently read; revoking entity access hides it from that caller's collection results. Rename/delete controls appear on the Collections tab. Deleting a collection removes its memberships, preserving entities and connections. Collection names are unique per account ignoring case and surrounding spaces.

The upgrade adds `atlas_collection` and `atlas_collection_entity` without changing existing records. Collection APIs enforce account ownership and check entity read access before adding a member. Tests include personal isolation, duplicate names, multiple membership, shared entities and revocation, deletion preservation, and the HTTP CRUD workflow. Run UI checks with `node --test src/test/js/*.test.cjs`; these include collection filtering and identity selection behavior. Live browser validation remains necessary.

Changing the Explore collection immediately redraws the map and resets its scroll position. Selecting an entity does not filter other members or their links. The title shows the collection name and visible entity count; there is no 20-entity display cap. Large maps scroll in both directions inside the map panel.

Map entity cards display personal collection membership as colored name badges. A collection keeps the same badge color across cards; names remain the primary identifier. Cards show up to two collection names and a +N more indicator, with complete membership in the hover tooltip. Entities without a collection are marked No collection. These badges also appear in All entities and do not represent sharing permissions. Named membership bubbles group entities with matching collection memberships; scroll to see all groups and members.


## Automatic map levels and bubbles

The map groups entities with **exactly the same collection memberships** into a rounded bubble. More collection memberships place an entity higher; bubbles with the same count share a level and are ordered by name. This is an organization rule, not a reputation or authority score. Each entity is drawn once, and existing relationship lines remain visible across bubbles.

For the family example, put father and mother in both **Family** and **Parents**, and put sons/daughters in **Family**. Choose Family in Explore: a broad Family boundary contains an upper Parents bubble (2 collections) and a lower Family only bubble (1 collection). No manual collection nesting or map levels are required. Adding a Children collection to the children would give them 2 memberships too, placing them at the same level as the parents under this rule. Membership counts always use all of your collections, even while filtering one collection. No family relationships are inferred or created by the layout; create parent/child connections explicitly to draw those lines.

The view recalculates after collection membership changes or changing the filter. Unassigned entities appear at level zero. The family boundary and bubbles are a visual arrangement only and do not change sharing or stored collection membership. Layout behavior is covered by simulated DOM tests; the final appearance still needs live browser checking.

The map centers its bubbles on each membership level and centers entity cards inside each bubble. The default map panel is taller (460px on desktop, 400px on small screens). **Expand map** opens the existing map workspace in a near-full-screen native dialog; **Restore map** or Escape returns it to its original position. Selection is preserved, and resizing recalculates the layout for the available width and height. Content larger than the viewport still scrolls. Simulated DOM tests cover centered placement and expansion/restoration; live browser layout still needs validation.

## Connections to a collection

In **Add connection**, choose a source entity, set **Target type** to **Whole collection**, select a collection, and enter the relationship and supporting note. For example: Me → CHILD_OF → Parents. The form previews current accessible members. This creates one connection to the collection, not separate connections to each member; it follows future collection membership changes.

The map draws a single line to the matching collection bubble. If members span multiple membership bubbles, or the collection is empty, one named collection target marker is shown instead. No entity cards are duplicated. Open the connection to see its target type and current members. Source entities still have to be visible in the selected map filter.

Collections are personal, so collection-target connections are visible only to the collection owner, even if someone grants access to the link itself. The UI omits sharing controls on these links. Other users cannot create connections to another user's private collection. Entity-to-entity links retain their existing sharing behavior. AI suggestion review continues to target individual entities; collection targets are an explicit manual choice.

The database upgrade preserves old entity targets and evidence, adds a nullable collection foreign key, and enforces exactly one target per connection. Do not downgrade the app against this schema. Deleting a referenced collection is blocked until its connections are deleted, preserving research records. Deleting a collection link uses the existing creator-only Delete connection action and leaves all entities intact. Tests cover both target types, migration repeatability, ownership, exclusivity, group privacy, map anchors, and the HTTP workflow. Live browser appearance remains to be verified.

Collection-target links meet the nearest visible boundary of the target bubble for each source entity, including rounded corners. A source below a Parents bubble connects to its lower edge. Existing individual links can be removed by opening their connection evidence and choosing Delete connection; adding a collection link does not automatically remove older individual links.

## Explicit collection map levels

In **Collections**, enter a **Map level** for each collection and select **Save level**. Lower integers appear higher: Parents 0, Children 1, Grandchildren 2. The setting persists per collection, is private to its owner, and accepts integers from -100 through 100. Leave it blank and save to clear the override.

When any collection represented in the view has an explicit level, the layout uses explicit levels instead of membership counts. Unconfigured bubbles use level 0 in that mode; bubbles at equal levels sit side by side regardless of membership count. An entity in multiple configured collections uses the largest level number, so a general Family level 0 does not override Children level 1. If no represented collection has a level, the previous membership-count placement remains automatic. Levels change placement only, not memberships, relationships, group access, or entity ownership. The map redraws after saving.
