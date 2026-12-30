package com.example.platform.component.authentication;

import com.example.platform.security.JwtProperties;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Real TCP HTTP Admin security validation with security explicitly enabled.
 * Uses @MockitoBean for JwtDecoder to avoid OIDC issuer connection requirement.
 * The mock delegates to LegacyHmacJwtDecoder for actual token verification.
 *
 * Uses Testcontainers PostgreSQL for disposable database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "preview"})
@TestPropertySource(properties = {
    "app.security.enabled=true",
    "app.analytics.enabled=true",
    "app.cli-tools.executables.binary-true=/usr/bin/true",
    "app.cli-tools.tools.noop.executable-key=binary-true",
    "app.cli-tools.tools.noop.timeout-millis=5000",
    "app.analytics.scheduler.enabled=false",
    "app.analytics.scheduler.tenants=other-tenant",
    "app.security.oauth2.enabled=true",
    "app.security.jwt.secret-key=test-only-insecure-key-replace-in-production-min-256-bits!!",
    "app.security.dev-auth-endpoint=true",
    "app.identity.api-key-auth-enabled=false",
    "spring.mvc.throw-exception-if-no-handler-found=true",
    "spring.web.resources.add-mappings=false"
})
class EnabledAdminSecurityTest extends PostgresTestContainerSupport {
    @Autowired
    EnabledAdminSecurityTest(
            JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
    }


    @MockitoBean
    private JwtDecoder jwtDecoder;

    private final JwtProperties jwtProperties;

    @LocalServerPort
    private int port;

    private HttpClient client;
    private String baseUrl;
    private JwtTestHelper jwtHelper;

    private static String ordinaryMemberId;
    private static String adminMemberId;
    private static final StringBuilder evidence = new StringBuilder();

    @BeforeAll
    static void seedAccounts(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db,
            @Autowired com.example.platform.identity.app.AccountMembershipService accounts,
            @Autowired com.example.platform.identity.app.BuiltinDataInitializer builtins) {
        builtins.init();
        var operator = com.example.platform.shared.authorization.CanonicalActor.system(
                "system:identity-provisioning", null);
        db.update("""
                insert into identity.tenant(id,name,status,created_at) values
                ('tenant-1','Security fixture','ACTIVE',now()),
                ('other-tenant','Other fixture','ACTIVE',now())
                """);
        db.update("""
                insert into identity.workspace(id,tenant_id,name,status,created_at,updated_at) values
                ('admin-ws','tenant-1','Workspace','ACTIVE',now(),now()),
                ('suspended-ws','tenant-1','Suspended','SUSPENDED',now(),now()),
                ('foreign-ws','other-tenant','Other','ACTIVE',now(),now())
                """);
        db.update("""
                insert into identity.project(id,tenant_id,workspace_id,name,status,created_at) values
                ('owned','tenant-1','admin-ws','Owned','ACTIVE',now()),
                ('unassigned','tenant-1','admin-ws','Hidden','ACTIVE',now()),
                ('foreign','other-tenant','foreign-ws','Other','ACTIVE',now())
                """);
        for (String subject : java.util.List.of("test-user", "test-admin", "tenant-admin")) {
            var account = accounts.provisionVerifiedAccount(operator, JwtTestHelper.ISSUER, subject);
            var membership = accounts.createMembership(operator, account, "tenant-1", subject,
                    subject + "@test.invalid", subject.equals("test-user") ? "MEMBER" : "ADMIN");
            if (subject.equals("test-user")) ordinaryMemberId = membership.membershipId();
            if (subject.equals("test-admin")) {
                adminMemberId = membership.membershipId();
                accounts.setPlatformAdministrator(operator, account, true);
                db.update("""
                        insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at)
                        values ('test-member','admin-ws',?,'VIEWER','ACTIVE',now(),now()),
                               ('suspended-member','suspended-ws',?,'VIEWER','ACTIVE',now(),now())
                        """, adminMemberId, adminMemberId);
                Assertions.assertEquals(1, db.update("""
                        insert into identity.user_role_assignment(id,tenant_id,project_id,user_id,role_id,created_at)
                        select 'test-read','tenant-1','owned',?,id,now() from identity.role where role_key='VIEWER'
                        """, membership.membershipId()));
            }
        }
    }

    @BeforeEach
    void setUp() {
        client = HttpClient.newHttpClient();
        baseUrl = "http://localhost:" + port;
        jwtHelper = new JwtTestHelper(jwtProperties);
        // Configure mock to delegate to real HMAC decode (jjwt, same logic as JwtAuthFilter)
        org.mockito.Mockito.when(jwtDecoder.decode(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(invocation -> decodeHmac(invocation.getArgument(0)));
    }


    private org.springframework.security.oauth2.jwt.Jwt decodeHmac(String token) {
        try {
            javax.crypto.SecretKey key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                    jwtProperties.secretKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            io.jsonwebtoken.Claims claims = io.jsonwebtoken.Jwts.parser()
                    .verifyWith(key)
                    .requireIssuer(JwtTestHelper.ISSUER).build()
                    .parseSignedClaims(token).getPayload();
            java.time.Instant issuedAt = claims.getIssuedAt() != null
                    ? claims.getIssuedAt().toInstant()
                    : java.time.Instant.now();
            java.time.Instant expiresAt = claims.getExpiration() != null
                    ? claims.getExpiration().toInstant()
                    : issuedAt.plusSeconds(3600);
            org.springframework.security.oauth2.jwt.Jwt.Builder builder =
                    org.springframework.security.oauth2.jwt.Jwt.withTokenValue(token)
                            .header("alg", "HS256")
                            .issuer(claims.getIssuer())
                            .subject(claims.getSubject())
                            .issuedAt(issuedAt)
                            .expiresAt(expiresAt);
            for (java.util.Map.Entry<String, Object> entry : claims.entrySet()) {
                String claimName = entry.getKey();
                if ("sub".equals(claimName) || "iss".equals(claimName)
                        || "iat".equals(claimName) || "exp".equals(claimName)) {
                    continue;
                }
                builder.claim(claimName, entry.getValue());
            }
            return builder.build();
        } catch (io.jsonwebtoken.JwtException ex) {
            throw new org.springframework.security.oauth2.jwt.JwtException("Invalid legacy HMAC JWT", ex);
        }
    }

    @AfterAll
    static void writeEvidence() {
        // The controlled runner persists stdout per target, including assertion failures.
        System.out.print(evidence);
    }

    // ========== Helper methods ==========

    private HttpResponse<String> httpGet(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> httpPost(String path, String token, String body) throws Exception {
        return httpPost(path, token, body, null);
    }

    private HttpResponse<String> httpPost(String path, String token, String body, String workspace) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .POST(HttpRequest.BodyPublishers.ofString(body != null ? body : "{}"))
            .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (workspace != null) builder.header("X-Workspace-Id", workspace);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> httpPut(String path, String token, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .method("PUT", HttpRequest.BodyPublishers.ofString(body != null ? body : "{}"))
            .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    // ========== Security-enabled baseline ==========

    @Test
    void deliveryAdministratorUsesProductionActorCompositionAcrossTenantScope() throws Exception {
        String admin = jwtHelper.adminToken();
        Assertions.assertEquals(404, httpGet("/api/admin/delivery/jobs?tenantId=other-tenant", admin).statusCode());
        var response = httpGet("/api/projects/owned/deliveries", admin);
        Assertions.assertEquals(200, response.statusCode());
        Assertions.assertEquals("[]", response.body());
        for (String project : java.util.List.of("unassigned", "foreign")) {
            Assertions.assertEquals(403, httpGet("/api/projects/" + project + "/deliveries", admin).statusCode());
        }
    }

    @Test
    void retainedReviewSummaryCannotReadOtherProjectsOrTenants() throws Exception {
        String admin = jwtHelper.adminToken();
        var owned = httpGet("/api/timelines/owned/t/reviews/workspace", admin);
        Assertions.assertEquals(200, owned.statusCode());
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owned.body());
        Assertions.assertEquals(5, body.size());
        for (String key : java.util.List.of("open", "approved", "changesRequested", "merged", "total")) {
            Assertions.assertEquals(0, body.required(key).intValue());
        }
        for (String other : java.util.List.of("unassigned", "foreign")) {
            var denied = httpGet("/api/timelines/" + other + "/t/reviews/workspace", admin);
            Assertions.assertEquals(403, denied.statusCode());
        }
    }

    @Test
    void auditReadsRequireThePersistedTenantAdministratorRole() throws Exception {
        String admin = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        String member = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        for (String endpoint : java.util.List.of("/api/audit/admin/categories", "/api/audit/compliance/overview")) {
            Assertions.assertEquals(401, httpGet(endpoint, null).statusCode());
            Assertions.assertEquals(403, httpGet(endpoint, member).statusCode());
            Assertions.assertEquals(200, httpGet(endpoint, admin).statusCode());
        }
        for (String endpoint : java.util.List.of("/api/audit/admin/records", "/api/audit/admin/records/one",
                "/api/audit/admin/records/export", "/api/audit/compliance/records",
                "/api/audit/compliance/records/category/ADMIN_AUDIT",
                "/api/audit/compliance/records/resource?resourceType=user&resourceId=u")) {
            Assertions.assertEquals(403, httpGet(endpoint, member).statusCode(), endpoint);
        }
    }

    @Test
    void commercialHistoryUsesThePersistedMemberAndCannotChangeTiers(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String member = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        String admin = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        String billing = "/api/billing/subjects/";
        Assertions.assertEquals(401, httpGet(billing + ordinaryMemberId, null).statusCode());
        Assertions.assertEquals(403, httpGet(billing + adminMemberId, member).statusCode());
        Assertions.assertEquals(403, httpGet(billing + "test-user", member).statusCode());
        Assertions.assertEquals(200, httpGet(billing + ordinaryMemberId, member).statusCode());
        for (String path : java.util.List.of("/api/commerce/events/recent/", "/api/commerce/revenue/",
                "/api/commerce/sessions/active-count/")) {
            Assertions.assertEquals(403, httpGet(path + "tenant-1", member).statusCode(), path);
            Assertions.assertEquals(403, httpGet(path + "other-tenant", admin).statusCode(), path);
            Assertions.assertEquals(200, httpGet(path + "tenant-1", admin).statusCode(), path);
        }

        String tiers = "select tenant_id,tier,updated_at from entitlement.tenant_entitlement_tier order by tenant_id";
        var before = db.queryForList(tiers);
        for (String actor : java.util.List.of(member, admin)) {
            for (String tenant : java.util.List.of("tenant-1", "other-tenant")) {
                Assertions.assertEquals(404, httpPut("/api/tenants/" + tenant + "/tier", actor,
                        "{\"tier\":\"TEAM\"}").statusCode());
            }
            Assertions.assertEquals(404, httpPost("/api/entitlements/policies/refresh", actor, null).statusCode());
        }
        Assertions.assertEquals(before, db.queryForList(tiers));
    }

    @Test
    void onlyTheRecordedMemberCanCancelTheirPendingCheckout(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String id = "cancel-by-member";
        String path = "/api/commerce/checkout-sessions/" + id + "/cancel";
        String member = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        String other = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        db.update("""
                insert into commerce.checkout_session
                    (id,checkout_session_code,tenant_id,user_id,product_id,canonical_product_code,offering_id,
                     offering_version,commercial_price_ref,commercial_price_version,amount_minor_snapshot,
                     currency_code_snapshot,session_status,created_at)
                values (?,?,'tenant-1',?,'seed-product-pro','pro_monthly','seed-offer-pro',1,'price-pro',1,9999,'USD','PENDING',now())
                """, id, id, ordinaryMemberId);
        String count = "select count(*) from commerce.purchase_order where checkout_session_id=?";
        String status = "select session_status from commerce.checkout_session where id=?";
        Assertions.assertEquals(401, httpPost(path, null, null).statusCode());
        Assertions.assertEquals(403, httpPost(path, other, "{\"userId\":\"" + ordinaryMemberId + "\"}").statusCode());
        Assertions.assertEquals("PENDING", db.queryForObject(status, String.class, id));
        Assertions.assertEquals(0, db.queryForObject(count, Integer.class, id));
        var result = httpPost(path, member, null);
        Assertions.assertEquals(200, result.statusCode());
        Assertions.assertEquals("CANCELLED", db.queryForObject(status, String.class, id));
        Assertions.assertEquals(403, httpPost(path, other, null).statusCode());
        var replay = httpPost(path, member, null);
        Assertions.assertEquals(200, replay.statusCode());
        Assertions.assertEquals(result.body(), replay.body());
        Assertions.assertEquals(1, db.queryForObject(count, Integer.class, id));
    }

    @Test
    void ledgerVisibilityTracksTheMembershipAndNotTheJwtRole(
            @Autowired com.example.platform.billing.app.BillingLedgerService ledger,
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String memberToken = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        String adminToken = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        String member = ordinaryMemberId;
        String personal = "/api/billing/me/history";
        for (String path : java.util.List.of("/api/billing/ledger", "/api/billing/usage")) {
            Assertions.assertEquals(403, httpGet(path, memberToken).statusCode(), path);
            Assertions.assertEquals(200, httpGet(path, adminToken).statusCode(), path);
        }
        db.update("""
                insert into identity.workspace_member(id,workspace_id,user_id,role,status,joined_at,updated_at)
                values ('ledger-reader','admin-ws',?,'VIEWER','ACTIVE',now(),now())
                """, member);
        ledger.writeEntry("tenant-1", null, member, "CHARGE", 725, "JPY", "fixture", "own", "personal");
        ledger.writeEntry("tenant-1", "admin-ws", member, "CHARGE", 125, "USD", "fixture", "workspace", "shared");
        ledger.writeEntry("tenant-1", "admin-ws", "other", "CHARGE", 300, "USD", "fixture", "someone", "hidden");
        var before = httpGet(personal, memberToken);
        Assertions.assertEquals(200, before.statusCode());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Assertions.assertEquals(2, json.readTree(before.body()).required("total").intValue());
        Assertions.assertFalse(before.body().contains("hidden"));
        Assertions.assertEquals(1, db.update("delete from identity.workspace_member where id='ledger-reader'"));
        var after = httpGet(personal, memberToken);
        Assertions.assertEquals(200, after.statusCode());
        var page = json.readTree(after.body());
        Assertions.assertEquals(1, page.required("total").intValue());
        Assertions.assertEquals("personal", page.at("/entries/0/description").asText());
        Assertions.assertEquals(725, page.at("/entries/0/amount").intValue());
        Assertions.assertEquals(725, page.at("/entries/0/amountMinor").longValue());
        Assertions.assertEquals(400, httpGet(personal + "?size=0", memberToken).statusCode());
        Assertions.assertEquals(3, ledger.getLedger("tenant-1").size());
    }

    @Test
    void navigationPreviewIsTenantBoundAndGlobalControlsRequireThePlatformAccount() throws Exception {
        var member = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        var local = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        var operator = jwtHelper.createToken("test-admin", "tenant-1", java.util.List.of("MEMBER"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var profile = httpGet("/api/me/navigation", member);
        Assertions.assertEquals(200, profile.statusCode());
        var groups = json.readTree(profile.body()).required("menuGroups");
        Assertions.assertTrue(groups.has("main"));
        Assertions.assertFalse(groups.has("admin"));
        Assertions.assertEquals(200, httpGet("/api/me/routes", member).statusCode());
        for (var path : java.util.List.of("/api/navigation/preview", "/api/admin/navigation/preview")) {
            Assertions.assertEquals(403, httpPost(path, member, "{\"roles\":[\"ADMIN\"]}").statusCode(), path);
            Assertions.assertEquals(403, httpPost(path, local, "{\"tenantId\":\"other-tenant\"}").statusCode(), path);
            var allowed = httpPost(path, local, "{\"tenantId\":\"tenant-1\"}");
            Assertions.assertEquals(200, allowed.statusCode(), path);
            Assertions.assertEquals(path.equals("/api/navigation/preview"),
                    json.readTree(allowed.body()).required("menuGroups").has("admin"));
        }
        String path = "/api/admin/navigation/routes";
        String route = """
                {"routeKey":"new-for-test","path":"/example","title":"Example","componentKey":"Example"}
                """;
        Assertions.assertEquals(403, httpPost(path, local, route).statusCode());
        Assertions.assertEquals(403, httpGet(path, local).statusCode());
        Assertions.assertEquals(201, httpPost(path, operator, route).statusCode());
        Assertions.assertEquals(409, httpPost(path, operator, route).statusCode());
        String item = path + "/new-for-test";
        Assertions.assertEquals(403, httpPut(item, local, "{}").statusCode());
        Assertions.assertEquals(403, httpPost(item + "/disable", local, "{}").statusCode());
        Assertions.assertEquals(200, httpPost(item + "/disable", operator, "{}").statusCode());
        var edited = httpPut(item, operator, "{\"title\":\"Changed\"}");
        Assertions.assertEquals(200, edited.statusCode());
        Assertions.assertFalse(json.readTree(edited.body()).required("enabled").booleanValue());
        Assertions.assertEquals(200, httpPost(item + "/enable", operator, "{}").statusCode());
    }

    @Test
    void globalFlagAdministrationAndPersonalEvaluationsUseDifferentScopes() throws Exception {
        var admin = jwtHelper.adminToken();
        var local = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("ADMIN"));
        var member = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String flags = "/api/admin/feature-flags";
        String body = """
                {"flagKey":"scope-check","name":"Internal definition","owner":"private-owner",
                 "flagType":"BOOLEAN","defaultValue":true,"targetingRules":[
                   {"ruleId":"internal-rule","flagKey":"scope-check","priority":1,"enabled":true,
                    "workspaceId":"admin-ws","userId":"%s","tenantId":"tenant-1"}]}
                """.formatted(adminMemberId);
        Assertions.assertNotEquals("test-admin", adminMemberId);
        for (var denied : java.util.List.of(local, member)) {
            Assertions.assertEquals(403, httpGet(flags, denied).statusCode());
            Assertions.assertEquals(403, httpPost(flags, denied, body).statusCode());
        }
        Assertions.assertEquals(201, httpPost(flags, admin, body).statusCode());
        String path = flags + "/scope-check";
        Assertions.assertEquals(403, httpGet(path, local).statusCode());
        Assertions.assertEquals(403, httpPost(path + "/disable", local, "{}").statusCode());
        Assertions.assertEquals(403, httpGet(path + "/evaluations", local).statusCode());
        Assertions.assertEquals(400, httpPost(path + "/rules", admin, "{}").statusCode());

        String evaluate = "/api/feature-flags/evaluate";
        String batch = "/api/feature-flags/batch-evaluate";
        String scoped = """
                {"flagKey":"scope-check","context":{"workspaceId":"admin-ws","userId":"%s","tenantId":"tenant-1"}}
                """.formatted(adminMemberId);
        var response = httpPost(evaluate, admin, scoped, "admin-ws");
        Assertions.assertEquals(200, response.statusCode());
        var decision = json.readTree(response.body()).required("decision");
        Assertions.assertTrue(decision.required("enabled").asBoolean());
        Assertions.assertEquals("RULE_MATCHED", decision.required("reasonCode").asText());
        for (String field : java.util.List.of("details", "providerType", "userId", "tenantId", "matchedRule")) {
            Assertions.assertFalse(decision.has(field), field);
        }
        var personal = httpGet("/api/me/feature-flags", member);
        Assertions.assertEquals(200, personal.statusCode());
        var values = json.readTree(personal.body());
        var own = java.util.stream.StreamSupport.stream(values.spliterator(), false)
                .map(row -> row.required("decision"))
                .filter(d -> d.required("flagKey").asText().equals("scope-check")).findFirst().orElseThrow();
        Assertions.assertFalse(own.required("enabled").asBoolean());
        Assertions.assertEquals("NO_MATCHING_RULE", own.required("reasonCode").asText());
        for (String hidden : java.util.List.of("targetingRules", "internal-rule", "private-owner", adminMemberId)) {
            Assertions.assertFalse(personal.body().contains(hidden));
        }

        String item = "{\"flagKey\":\"scope-check\"}";
        for (String ws : java.util.List.of("foreign-ws", "suspended-ws", "missing-ws")) {
            Assertions.assertEquals(403, httpPost(evaluate, admin, item, ws).statusCode(), ws);
        }
        Assertions.assertEquals(403, httpPost(evaluate, member, item, "admin-ws").statusCode());
        Assertions.assertEquals(403, httpPost(evaluate, admin, scoped).statusCode());
        Assertions.assertEquals(403, httpPost(evaluate, admin, scoped.replace(adminMemberId, "test-admin"), "admin-ws").statusCode());
        var paired = httpPost(batch, admin, "[" + scoped + "," + item + "]", "admin-ws");
        Assertions.assertEquals(200, paired.statusCode());
        Assertions.assertEquals(2, json.readTree(paired.body()).size());
        Assertions.assertFalse(paired.body().contains("internal-rule"));
        var latest = json.readTree(httpGet(path + "/evaluations?limit=1", admin).body());
        Assertions.assertEquals(1, latest.size());
        Assertions.assertEquals(adminMemberId, latest.get(0).required("actor").asText());
        for (var bad : java.util.List.of(scoped.replace("tenant-1", "other-tenant"),
                scoped.replace("admin-ws", "foreign-ws"), scoped.replace(adminMemberId, ordinaryMemberId))) {
            Assertions.assertEquals(403, httpPost(batch, admin, "[" + scoped + "," + bad + "]", "admin-ws").statusCode());
        }
        Assertions.assertEquals(latest, json.readTree(httpGet(path + "/evaluations?limit=1", admin).body()));
    }

    @Test
    void ruleAppendsSurviveConcurrentStateUpdatesAndPartialReplacementRollsBack(
            @Autowired com.example.platform.policy.featureflag.FeatureFlagService flags,
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String key = "transaction-check";
        String path = "/api/admin/feature-flags";
        var admin = jwtHelper.adminToken();
        String body = """
                {"flagKey":"transaction-check","name":"Original","flagType":"BOOLEAN","defaultValue":true}
                """;
        Assertions.assertEquals(201, httpPost(path, admin, body).statusCode());
        String item = path + "/" + key;
        String append = """
                {"ruleId":"first","enabled":true,"tenantId":"tenant-1"}
                """;
        Assertions.assertEquals(201, httpPost(item + "/rules", admin, append).statusCode());
        String first = db.queryForObject("""
                select id from policy.feature_flag_targeting_rule
                where flag_key=? and rule_id='first' and priority=(rule_json::json->>'priority')::int
                  and flag_key=rule_json::json->>'flagKey' and rule_id=rule_json::json->>'ruleId'
                """, String.class, key);
        Assertions.assertEquals(200, httpPost(item + "/disable", admin, "{}").statusCode());
        Assertions.assertEquals(200, httpPost(item + "/enable", admin, "{}").statusCode());
        var original = flags.getFlag(key).orElseThrow();
        Assertions.assertEquals(1, original.targetingRules().size());
        var valid = original.targetingRules().getFirst();
        var invalid = new com.example.platform.policy.featureflag.domain.FeatureFlagTargetingRule(
                "x".repeat(65), key, 10, true, null, null, null, null, null, null,
                null, null, null, null, null, null);
        var replacement = new com.example.platform.policy.featureflag.domain.FeatureFlagDefinition(
                key, "Should roll back", null, original.flagType(), false, java.util.List.of(),
                java.util.List.of(valid, invalid), false, null, java.util.List.of(), null, null, false);
        Assertions.assertThrows(org.springframework.dao.DataAccessException.class, () -> flags.updateFlag(key, replacement));
        Assertions.assertEquals(original, flags.getFlag(key).orElseThrow());
        Assertions.assertEquals(first, db.queryForObject("""
                select id from policy.feature_flag_targeting_rule where flag_key=?
                """, String.class, key));

        var start = new java.util.concurrent.CyclicBarrier(3);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(3)) {
            var tasks = java.util.stream.IntStream.range(0, 3).mapToObj(i -> executor.submit(() -> {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                if (i == 0) return httpPost(item + "/disable", admin, "{}").statusCode();
                return httpPost(item + "/rules", admin, append.replace("first", "added-" + i)).statusCode();
            })).toList();
            for (int i = 0; i < tasks.size(); i++) {
                Assertions.assertEquals(i == 0 ? 200 : 201, tasks.get(i).get(20, java.util.concurrent.TimeUnit.SECONDS));
            }
        }
        var current = flags.getFlag(key).orElseThrow();
        Assertions.assertFalse(current.enabled());
        Assertions.assertEquals(3, current.targetingRules().size());
        Assertions.assertEquals(java.util.Set.of("first", "added-1", "added-2"), current.targetingRules().stream()
                .map(r -> r.ruleId()).collect(java.util.stream.Collectors.toSet()));
        Assertions.assertEquals(200, httpPost(item + "/archive", admin, "{}").statusCode());
        Assertions.assertEquals(current.targetingRules(), flags.getFlag(key).orElseThrow().targetingRules());
        Assertions.assertEquals(first, db.queryForObject("""
                select id from policy.feature_flag_targeting_rule where flag_key=? and rule_id='first'
                """, String.class, key));
    }

    @Test
    void signedRoleCannotReplaceAccountOrMembership() throws Exception {
        String tenantAdmin = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("ADMIN"));
        Assertions.assertEquals(403, httpGet("/api/identity/admin/tenants", tenantAdmin).statusCode());
        String forgedRole = jwtHelper.createToken("test-user", "tenant-1", java.util.List.of("ADMIN"));
        Assertions.assertEquals(403, httpGet("/api/admin/feature-flags", forgedRole).statusCode());
        String missing = jwtHelper.createToken("missing", "tenant-1", java.util.List.of("ADMIN"));
        Assertions.assertEquals(403, httpGet("/api/admin/feature-flags", missing).statusCode());
    }

    @Test
    void securityEnabled_serverStarts() throws Exception {
        HttpResponse<String> response = httpGet("/actuator/health", null);
        evidence.append(String.format("HEALTH: %d%n", response.statusCode()));
        Assertions.assertEquals(200, response.statusCode(), "Health should return 200");
    }

    // ========== Removed routes under security ==========

    @Test
    void removedRoutes_authorizedReturn404() throws Exception {
        String admin = jwtHelper.adminToken();
        String[][] routes = {
            {"POST", "/api/admin/billing/pricing-rules"},
            {"GET", "/api/admin/billing/pricing-rules"},
            {"POST", "/api/admin/billing/pricing-rules/price-pro/archive"},
            {"POST", "/api/admin/billing/pricing-preview"},
            {"POST", "/api/admin/billing/custom-pricing"},
            {"POST", "/api/admin/billing/discount-policies"},
            {"GET", "/api/admin/billing/discount-policies"},
            {"GET", "/api/projects/owned/dashboard"},
            {"GET", "/api/projects/owned/dashboard/activity"},
            {"GET", "/api/projects/owned/dashboard/pending"},
            {"GET", "/api/projects/owned/dashboard/health"},
            {"GET", "/api/render/presets"},
            {"GET", "/api/render/profiles"},
            {"GET", "/api/render/jobs/rj1"},
            {"GET", "/api/render/jobs"},
            {"POST", "/api/render/jobs"},
            {"POST", "/api/render/jobs/submit"},
            {"POST", "/api/render/jobs/rj1/retry"},
            {"POST", "/api/tenants/t1/projects/p1/render-jobs/rj1/execute-local"},
        };
        for (String[] route : routes) {
            HttpResponse<String> response;
            if ("GET".equals(route[0])) {
                response = httpGet(route[1], admin);
            } else {
                response = httpPost(route[1], admin, null);
            }
            evidence.append(String.format("REMOVED_%s %s: %d (authorized)%n", route[0], route[1], response.statusCode()));
            Assertions.assertEquals(404, response.statusCode(),
                "Removed route should return 404 with authorized request: " + route[0] + " " + route[1]);
        }
    }

    // ========== Anonymous Admin access ==========

    @Test
    void anonymousAdmin_reads_rejected() throws Exception {
        String[] adminPaths = {
            "/api/admin/feature-flags",
            "/api/admin/billing/plans",
            "/api/admin/delivery/destinations",
            "/api/identity/admin/tenants",
        };
        for (String path : adminPaths) {
            HttpResponse<String> response = httpGet(path, null);
            int status = response.statusCode();
            evidence.append(String.format("ANON_ADMIN_READ %s: %d%n", path, status));
            Assertions.assertTrue(status == 401 || status == 403,
                "Anonymous admin read should be rejected: " + path + " got " + status);
        }
    }

    @Test
    void anonymousAdmin_mutations_rejected() throws Exception {
        String[][] mutations = {
            {"POST", "/api/admin/feature-flags"},
            {"PUT", "/api/admin/notifications/events/test"},
            {"POST", "/api/admin/notifications/events/test"},
            {"POST", "/api/admin/notifications/deliveries/d1/retry"},
        };
        for (String[] mutation : mutations) {
            HttpResponse<String> response = "PUT".equals(mutation[0])
                    ? httpPut(mutation[1], null, "{}") : httpPost(mutation[1], null, "{}");
            int status = response.statusCode();
            evidence.append(String.format("ANON_ADMIN_MUTATION %s %s: %d%n", mutation[0], mutation[1], status));
            Assertions.assertTrue(status == 401 || status == 403,
                "Anonymous admin mutation should be rejected: " + mutation[1] + " got " + status);
        }
    }

    // ========== Non-admin access ==========

    @Test
    void tenantKeyAndPlatformOperationsUseDifferentPersistedGrants(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String local = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("MEMBER"));
        String platform = jwtHelper.adminToken();
        String scope = "/api/admin/tenants/tenant-1/ai/litellm-key";
        String foreign = "/api/admin/tenants/other-tenant/ai/litellm-key";
        String sql = "select count(*) from infrastructure.tenant_litellm_virtual_key";
        int before = db.queryForObject(sql, Integer.class);
        Assertions.assertEquals(200, httpGet(scope, local).statusCode());
        Assertions.assertEquals(403, httpGet(scope, jwtHelper.nonAdminToken()).statusCode());
        for (String caller : java.util.List.of(local, platform)) {
            Assertions.assertEquals(403, httpGet(foreign, caller).statusCode());
            var response = httpPut(foreign, caller, "{\"virtualKey\":\"private-marker\"}");
            Assertions.assertEquals(403, response.statusCode());
            Assertions.assertFalse(response.body().contains("private-marker"));
            var delete = HttpRequest.newBuilder(URI.create(baseUrl + foreign))
                    .header("Authorization", "Bearer " + caller).DELETE().build();
            Assertions.assertEquals(403, client.send(delete, HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        Assertions.assertEquals(403, httpGet("/api/admin/platform/readiness", local).statusCode());
        Assertions.assertEquals(403, httpPost("/api/admin/platform/migrate/litellm-keys-to-vault", local, "{}").statusCode());
        Assertions.assertEquals(200, httpGet("/api/admin/platform/readiness", platform).statusCode());
        Assertions.assertEquals(before, db.queryForObject(sql, Integer.class));
        Assertions.assertEquals(0, db.queryForObject("select count(*) from policy.audit_records "
                + "where action like 'ADMIN_%LITELLM_KEY' and payload like '%private-marker%'", Integer.class));
    }

    @Test
    void manualAnalyticsUsesMembershipAndIgnoresSchedulerTargets(
            @Autowired org.springframework.jdbc.core.JdbcTemplate db) throws Exception {
        String root = "/api/analytics";
        String member = jwtHelper.nonAdminToken();
        String local = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("ADMIN"));
        String admin = jwtHelper.adminToken();
        String events = root + "/events";
        String profile = root + "/internal/rebuild-profiles";
        String segments = root + "/internal/rebuild-segments";
        String status = root + "/internal/scheduler-status";
        var members = java.util.List.of(member, local);
        db.update("""
                insert into analytics.user_profile(profile_id,tenant_id,user_id,total_actions)
                values ('own-profile','tenant-1',?,0),('foreign-profile','other-tenant',?,23)
                """, ordinaryMemberId, ordinaryMemberId);
        var foreign = db.queryForMap("select * from analytics.user_profile where profile_id='foreign-profile'");
        Assertions.assertEquals(401, httpPost(profile, null, null).statusCode());
        for (String token : members) {
            Assertions.assertEquals(403, httpPost(profile, token, null).statusCode());
            Assertions.assertEquals(403, httpPost(segments, token, null).statusCode());
            Assertions.assertEquals(403, httpGet(status, token).statusCode());
            Assertions.assertEquals(403, httpGet(events, token).statusCode());
            Assertions.assertEquals(403, httpGet(root + "/profiles/" + adminMemberId, token).statusCode());
        }
        Assertions.assertEquals(403, httpPost(segments + "?tenantId=other-tenant", admin, null).statusCode());
        Assertions.assertEquals(403, httpPost(profile + "?tenantId=other-tenant", admin, null).statusCode());
        String body = "{\"eventType\":\"use\",\"action\":\"edit\",\"userId\":\"%s\"}";
        Assertions.assertEquals(403, httpPost(events, member, body.formatted(adminMemberId)).statusCode());
        Assertions.assertEquals(0, db.queryForObject("select count(*) from analytics.user_behavior_event", Integer.class));
        Assertions.assertEquals(0, db.queryForObject("select count(*) from analytics.user_segment", Integer.class));
        Assertions.assertEquals(200, httpPost(events, member, body.formatted(ordinaryMemberId)).statusCode());
        Assertions.assertEquals(200, httpGet(status, admin).statusCode());
        Assertions.assertEquals(200, httpPost(profile, admin, null).statusCode());
        Assertions.assertEquals(1, db.queryForObject(
                "select total_actions from analytics.user_profile where profile_id='own-profile'", Integer.class));
        Assertions.assertEquals(200, httpGet(root + "/profiles/" + ordinaryMemberId, member).statusCode());
        Assertions.assertEquals(200, httpPost(segments, admin, null).statusCode());
        Assertions.assertEquals(6, db.queryForObject(
                "select count(*) from analytics.user_segment where tenant_id='tenant-1'", Integer.class));
        Assertions.assertEquals(0, db.queryForObject(
                "select count(*) from analytics.user_segment where tenant_id='other-tenant'", Integer.class));
        db.update("""
                insert into analytics.user_profile(profile_id,tenant_id,user_id)
                values ('parse-failure','tenant-1',?)
                """, adminMemberId);
        db.update("""
                insert into analytics.user_behavior_event(event_id,tenant_id,user_id,event_type,metadata_json)
                values ('unreadable','tenant-1',?,'use','{')
                """, adminMemberId);
        var partial = httpPost(profile, admin, null);
        Assertions.assertEquals(500, partial.statusCode());
        Assertions.assertFalse(partial.body().contains("completed"));
        Assertions.assertEquals(0, db.queryForObject(
                "select total_actions from analytics.user_profile where profile_id='parse-failure'", Integer.class));
        Assertions.assertEquals(foreign, db.queryForMap(
                "select * from analytics.user_profile where profile_id='foreign-profile'"));
    }

    @Test
    void extensionOperationsUsePersistedPlatformGrantAndConfiguredRecipesOnly() throws Exception {
        String root = "/api/extensions";
        String platform = jwtHelper.adminToken();
        String local = jwtHelper.createToken("tenant-admin", "tenant-1", java.util.List.of("ADMIN"));
        var reads = java.util.List.of("/catalog", "/noop", "/noop/history", "/cli-tools",
                "/noop/audit-events", "/audit-events/recent");
        Assertions.assertEquals(401, httpGet(root + "/catalog", null).statusCode());
        for (String token : java.util.List.of(jwtHelper.nonAdminToken(), local)) {
            for (String suffix : reads) {
                Assertions.assertEquals(403, httpGet(root + suffix, token).statusCode(), suffix);
            }
            Assertions.assertEquals(403, httpPost(root + "/cli-tools/noop/run", token, "{}").statusCode());
            Assertions.assertEquals(403, httpPost(root + "/cli-tools/unknown/run", token, "{}").statusCode());
        }
        for (String suffix : reads) {
            Assertions.assertEquals("/noop".equals(suffix) ? 404 : 200,
                    httpGet(root + suffix, platform).statusCode(), suffix);
        }
        Assertions.assertEquals(400, httpGet(root + "/audit-events/recent?limit=-1", platform).statusCode());
        Assertions.assertEquals(404, httpPost(root + "/cli-tools/unknown/run", platform, "{}").statusCode());
        var result = httpPost(root + "/cli-tools/noop/run", platform, "{}");
        Assertions.assertEquals(200, result.statusCode());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Assertions.assertEquals(json.readTree("{\"exitCode\":0}"), json.readTree(result.body()));
        var retired = httpPost(root + "/tool-run", platform, "{}");
        Assertions.assertTrue(java.util.Set.of(404, 405).contains(retired.statusCode()), "old tool route " + retired.statusCode());
    }

    @Test
    void nonAdmin_reads_rejectedByAuthorization() throws Exception {
        String nonAdmin = jwtHelper.nonAdminToken();
        String[] adminPaths = {
            "/api/admin/feature-flags",
            "/api/admin/billing/plans",
            "/api/admin/platform/readiness",
        };
        for (String path : adminPaths) {
            HttpResponse<String> response = httpGet(path, nonAdmin);
            int status = response.statusCode();
            evidence.append(String.format("NONADMIN_ADMIN_READ %s: %d%n", path, status));
            // Non-admin authenticated user should get 403 (authorization rejected)
            Assertions.assertEquals(403, status,
                "Non-admin admin read should be rejected by authorization: " + path + " got " + status);
        }
    }

    @Test
    void nonAdmin_mutations_rejectedByAuthorization() throws Exception {
        String nonAdmin = jwtHelper.nonAdminToken();
        String[][] mutations = {
            {"POST", "/api/admin/feature-flags"},
            {"PUT", "/api/admin/notifications/events/test"},
        };
        for (String[] mutation : mutations) {
            HttpResponse<String> response;
            if ("PUT".equals(mutation[0])) {
                response = httpPut(mutation[1], nonAdmin, "{}");
            } else {
                response = httpPost(mutation[1], nonAdmin, "{}");
            }
            int status = response.statusCode();
            evidence.append(String.format("NONADMIN_ADMIN_MUTATION %s %s: %d%n", mutation[0], mutation[1], status));
            // Non-admin authenticated user should get 403 (authorization rejected)
            Assertions.assertEquals(403, status,
                "Non-admin admin mutation should be rejected by authorization: " + mutation[1] + " got " + status);
        }
    }

    // ========== Authorized Admin access ==========

    @Test
    void authorizedAdmin_read_reachesBoundary() throws Exception {
        String admin = jwtHelper.adminToken();
        HttpResponse<String> response = httpGet("/api/admin/feature-flags", admin);
        int status = response.statusCode();
        evidence.append(String.format("ADMIN_READ /admin/feature-flags: %d%n", status));
        Assertions.assertEquals(200, status,
            "Authorized admin read should reach handler: got " + status);
    }

    @Test
    void authorizedAdmin_mutation_invalidInput_returns400() throws Exception {
        String admin = jwtHelper.adminToken();
        // Empty body {} should fail Bean Validation (missing flagKey, flagType)
        HttpResponse<String> response = httpPost("/api/admin/feature-flags", admin, "{}");
        int status = response.statusCode();
        evidence.append(String.format("ADMIN_MUTATION_INVALID /admin/feature-flags: %d%n", status));
        // Invalid input should return 400 (validation failure), not 500
        Assertions.assertEquals(400, status,
            "Authorized admin mutation with invalid input should return 400: got " + status);
    }

    // ========== Identity admin route ==========

    @Test
    void identityAdminTenants_anonymous_rejected() throws Exception {
        HttpResponse<String> response = httpGet("/api/identity/admin/tenants", null);
        int status = response.statusCode();
        evidence.append(String.format("IDENTITY_ADMIN_ANON: %d%n", status));
        Assertions.assertTrue(status == 401 || status == 403,
            "Anonymous identity/admin should be rejected: got " + status);
    }

    @Test
    void identityAdminTenants_nonAdmin_rejected() throws Exception {
        String nonAdmin = jwtHelper.nonAdminToken();
        HttpResponse<String> response = httpGet("/api/identity/admin/tenants", nonAdmin);
        int status = response.statusCode();
        evidence.append(String.format("IDENTITY_ADMIN_NONADMIN: %d%n", status));
        Assertions.assertEquals(403, status,
            "Non-admin identity/admin should be rejected: got " + status);
    }

    @Test
    void identityAdminTenants_admin_reachesBoundary() throws Exception {
        String admin = jwtHelper.adminToken();
        HttpResponse<String> response = httpGet("/api/identity/admin/tenants", admin);
        int status = response.statusCode();
        evidence.append(String.format("IDENTITY_ADMIN_ADMIN: %d%n", status));
        Assertions.assertEquals(200, status,
            "Admin identity/admin should reach handler: got " + status);
    }

    // ========== Dev routes under security ==========

    @Test
    void devRoutes_absentUnderSecurity() throws Exception {
        String admin = jwtHelper.adminToken();
        String[] devPaths = {
            "/dev/storage-delivery-profiles",
            "/dev/ingest/preflight-policy",
        };
        for (String path : devPaths) {
            HttpResponse<String> response = httpGet(path, admin);
            evidence.append(String.format("DEV_%s: %d%n", path, response.statusCode()));
            Assertions.assertEquals(404, response.statusCode(),
                "Dev route should be absent: " + path);
        }
    }

    // ========== SPA fallback under security ==========

    @Test
    void retiredOptimizationSubmitHasNoHandlerAfterBearerAuthentication() throws Exception {
        for (String token : java.util.List.of(jwtHelper.nonAdminToken(), jwtHelper.adminToken())) {
            var response = httpPost("/api/product/optimization/analyze", token, "[]");
            Assertions.assertEquals(404, response.statusCode());
        }
    }

    @Test
    void spaFallback_notBackend() throws Exception {
        String admin = jwtHelper.adminToken();
        String[] paths = {
            "/api/does-not-exist",
            "/dev/does-not-exist",
            "/admin/does-not-exist",
        };
        for (String path : paths) {
            HttpResponse<String> response = httpGet(path, admin);
            evidence.append(String.format("UNKNOWN_%s: %d%n", path, response.statusCode()));
            Assertions.assertEquals(404, response.statusCode(),
                "Unknown backend path should return 404: " + path);
        }
    }

    // ========== Canonical routes under security ==========

    @Test
    void canonicalRenderRead_requiresProjectPermissionDespiteJwtAdminRole() throws Exception {
        String admin = jwtHelper.adminToken();
        HttpResponse<String> response = httpGet("/api/tenants/t1/projects/p1/render-jobs", admin);
        evidence.append(String.format("CANONICAL_LIST: %d%n", response.statusCode()));
        Assertions.assertEquals(403, response.statusCode(),
            "JWT admin role without canonical Project READ permission must not disclose Render inventory");
    }

    // ========== Error response safety ==========

    @Test
    void errorResponses_noSecretsExposed() throws Exception {
        // Check that 401/403 responses don't expose stack traces or internal details
        HttpResponse<String> anonResponse = httpGet("/api/admin/feature-flags", null);
        String body = anonResponse.body();
        evidence.append(String.format("ANON_ERROR_BODY_LENGTH: %d%n", body.length()));

        // Should not contain stack traces, SQL, credentials, etc.
        Assertions.assertFalse(body.contains("Exception"), "Error response should not contain exception class names");
        Assertions.assertFalse(body.contains("at com.example"), "Error response should not contain stack traces");
        Assertions.assertFalse(body.contains("jdbc:"), "Error response should not contain JDBC URLs");
        Assertions.assertFalse(body.contains("password"), "Error response should not contain password references");
    }
}
