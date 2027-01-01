package com.example.platform.preview;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test","preview"})
@TestPropertySource(properties={"app.security.enabled=true","app.security.oauth2.enabled=false",
        "app.identity.api-key-auth-enabled=false","app.security.dev-auth-endpoint=false",
        "app.outbox.dispatcher-enabled=true","storage.s3.enabled=false",
        "app.security.jwt.secret-key=isolated-contract-test-key-at-least-256-bits"})
class OutboxOpenApiTest extends PostgresTestContainerSupport {
    @LocalServerPort int port;

    private static final Set<String> RETIRED_WRITES = Set.of(
            "/api/internal/outbox/process-once", "/api/outbox/dispatch",
            "/api/outbox/process-once/{outboxId}", "/api/outbox/process-batch",
            "/api/outbox/retry/{outboxId}", "/api/outbox/dead-letter/{outboxId}",
            "/api/outbox/retry-due");

    @Test
    void globalReadsRequireAnActivePlatformAdministratorAndCannotDispatch(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db,
            @Autowired com.example.platform.identity.app.AccountMembershipService accounts,
            @Autowired com.example.platform.security.JwtProperties signing) throws Exception {
        var operator = com.example.platform.shared.authorization.CanonicalActor.system(
                "system:identity-provisioning", null);
        String tenant = "events-" + java.util.UUID.randomUUID();
        db.update("insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",
                tenant, tenant);
        String account = accounts.provisionVerifiedAccount(operator, "urn:media-platform:local-hmac", tenant);
        accounts.createMembership(operator, account, tenant, tenant, tenant + "@test.invalid", "ADMIN");
        var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                signing.secretKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String token = io.jsonwebtoken.Jwts.builder().subject(tenant).claim("tenantId", tenant)
                .claim("platformAdministrator", true).claim("roles", java.util.List.of("ADMIN"))
                .expiration(java.util.Date.from(java.time.Instant.now().plusSeconds(300)))
                .signWith(key).compact();
        var client = HttpClient.newHttpClient();
        var reads = Set.of("outbox/overview", "outbox/recent", "outbox/failed",
                "outbox/dead-letter", "internal/outbox/events");
        for (boolean enabled : new boolean[]{false, true, false}) {
            accounts.setPlatformAdministrator(operator, account, enabled);
            for (String path : reads) {
                var request = authenticated("/api/" + path, token).GET().build();
                assertEquals(enabled ? 200 : 403, client.send(request,
                        HttpResponse.BodyHandlers.discarding()).statusCode(), path);
            }
            if (enabled) {
                for (String path : RETIRED_WRITES) {
                    var request = authenticated(path.replace("{outboxId}", "absent"), token)
                            .POST(HttpRequest.BodyPublishers.noBody()).build();
                    assertEquals(404, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode(), path);
                }
            }
        }
    }

    private HttpRequest.Builder authenticated(String path, String token) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(15)).header("Authorization", "Bearer " + token);
    }

    @Test void outboxRegistrationDoesNotRenameUnrelatedClientMethods() throws Exception {
        assertContract(port, true);
    }

    static void assertContract(int port, boolean dispatch) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                .timeout(java.time.Duration.ofSeconds(45)).GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        var schema = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body());
        assertTrue(schema.path("openapi").asText().startsWith("3.1."));
        String scratch = System.getProperty("media.platform.pg18.scratch");
        if (scratch != null) {
            Files.write(Path.of(scratch).resolve("runtime-openapi.json"), response.body(), StandardOpenOption.CREATE_NEW);
        }
        var config = schema.path("components").path("schemas").path("UpsertConfigRequest").path("properties");
        for (String key : Set.of("namespaceKey","configKey")) {
            assertEquals(1, config.path(key).path("minLength").asInt());
            assertEquals(128, config.path(key).path("maxLength").asInt());
        }
        var paths = schema.path("paths");
        for (String path : RETIRED_WRITES) assertFalse(paths.has(path), path);
        for (String path : Set.of("/api/projects/{projectId}/dashboard",
                "/api/projects/{projectId}/dashboard/health", "/api/projects/{projectId}/dashboard/activity",
                "/api/projects/{projectId}/dashboard/pending", "/api/render/presets", "/api/render/profiles",
                "/api/admin/billing/pricing-rules", "/api/admin/billing/pricing-rules/{ruleKey}/archive",
                "/api/admin/billing/pricing-preview", "/api/admin/billing/custom-pricing",
                "/api/admin/billing/discount-policies")) {
            assertFalse(paths.has(path), path);
        }
        assertTrue(paths.has("/api/billing/usage"));
        assertFalse(paths.has("/api/billing/quote"));
        assertFalse(paths.has("/api/billing/ledger"));
        assertTrue(paths.has("/api/timelines/{projectId}/{timelineId}/reviews/workspace"));
        var access = paths.path("/api/tenants/{tenantId}/projects/{projectId}/source-artifacts/{artifactId}/content");
        assertFalse(access.path("get").path("operationId").asText().isBlank());
        assertEquals(dispatch, paths.has("/api/outbox/overview"));
        assertEquals(dispatch, paths.has("/api/internal/outbox/events"));
        assertEquals(!dispatch, paths.has("/api/dev/auth/token"));
        var ids = new HashSet<String>();
        paths.forEach(path -> path.fields().forEachRemaining(entry -> {
            if (Set.of("get","post","put","delete","patch","head","trace","options").contains(entry.getKey())) {
                String id = entry.getValue().path("operationId").asText();
                assertFalse(id.isBlank());
                assertTrue(ids.add(id), "duplicate operationId " + id);
            }
        }));
        assertEquals("previewNavigation_1", paths.path("/api/admin/navigation/preview")
                .path("post").path("operationId").asText());
        assertEquals("get_3", paths.path("/api/render/projects/{projectId}/timeline/revisions/{revisionId}")
                .path("get").path("operationId").asText());
        assertEquals("get_4", paths.path("/api/projects/{projectId}/deliveries/{deliveryId}")
                .path("get").path("operationId").asText());
        assertEquals("overview_7", paths.path("/api/artifact/catalog/overview").path("get").path("operationId").asText());
        assertEquals("overview_6", paths.path("/api/audit/compliance/overview").path("get").path("operationId").asText());
        assertEquals("overview_4", paths.path("/api/identity/access/overview").path("get").path("operationId").asText());
        assertEquals("overview_3", paths.path("/api/observability/overview").path("get").path("operationId").asText());
        assertEquals("overview_1", paths.path("/api/policy/governance/overview").path("get").path("operationId").asText());
        if (dispatch) assertEquals("overview_2", paths.path("/api/outbox/overview").path("get").path("operationId").asText());
        paths.fieldNames().forEachRemaining(path -> {
            assertFalse(path.matches("/api/preview/media/?"));
            assertFalse(path.matches("/api/(?:projects/[^/]+/|assets/[^/]+/)?products(?:/.*)?"));
        });
    }

    @Test
    void groupsFollowMountedRoutesWithoutMixingInternalAndPublicOperations() throws Exception {
        var client = HttpClient.newHttpClient();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String group : Set.of("public-v1", "internal", "render", "web-api")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs/" + group))
                    .timeout(java.time.Duration.ofSeconds(45)).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode(), group);
            var paths = json.readTree(response.body()).path("paths");
            assertFalse(paths.isEmpty(), group);
            paths.fieldNames().forEachRemaining(path -> {
                assertFalse(path.startsWith("/api/extensions/"), path);
                assertEquals("internal".equals(group), path.startsWith("/api/internal/"), path);
            });
            switch (group) {
                case "public-v1" -> {
                    assertTrue(paths.has("/api/audit/compliance/overview"));
                }
                case "internal" -> assertTrue(paths.has("/api/internal/outbox/events"));
                case "web-api", "render" -> {
                    assertTrue(paths.path("/api/render-jobs").has("post"));
                    assertTrue(paths.has("/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{jobId}"));
                    assertFalse(paths.has("/api/render/jobs"));
                    if (group.equals("web-api")) {
                        assertTrue(paths.has("/api/render/projects/{projectId}/revisions/{revisionId}/feasibility"));
                        assertTrue(paths.has("/api/prompts/executions"));
                        for (String action : Set.of("preview", "apply")) {
                            assertTrue(paths.has("/api/tenants/{tenantId}/projects/{projectId}"
                                    + "/timeline-operations/batch/v2/" + action));
                        }
                    }
                }
                default -> fail(group);
            }
        }
    }
}
