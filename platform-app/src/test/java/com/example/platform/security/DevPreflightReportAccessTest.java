package com.example.platform.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.security.enabled=true", "app.security.oauth2.enabled=false",
        "app.security.jwt.secret-key=" + DevAuthSecurityTest.JWT_SECRET,
        "app.identity.api-key-auth-enabled=false", "app.outbox.dispatcher-enabled=false",
        "ingest.preflight.upload-integration.enabled=true",
        "ingest.preflight.safe-report.persistence.mode=DEV_PREVIEW_EPHEMERAL_ONLY"})
@ActiveProfiles({"dev", "test", "preview"})
class DevPreflightReportAccessTest extends PostgresTestContainerSupport {
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean SafePreflightReportRecordRepository reports;
    @Autowired org.springframework.context.ApplicationContext context;

    @Test
    void oldUploadFlagCannotEnableAWritingBean() {
        assertEquals("true", context.getEnvironment().getProperty("ingest.preflight.upload-integration.enabled"));
        for (String bean : java.util.List.of("uploadReportOnlyPreflightHook", "safePreflightReportPersistenceWriter",
                "safePreflightReportRecordMapper")) {
            org.junit.jupiter.api.Assertions.assertFalse(context.containsBean(bean));
        }
    }
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private static final String ROOT = "/dev/tenants/local/projects/allowed/ingest/preflight/safe-reports";

    private HttpResponse<String> get(String path, boolean authenticated) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (authenticated) {
            var token = io.jsonwebtoken.Jwts.builder().subject("reader").claim("tenantId", "local")
                    .claim("roles", List.of("MEMBER")).expiration(new java.util.Date(System.currentTimeMillis() + 60000))
                    .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                            DevAuthSecurityTest.JWT_SECRET.getBytes(StandardCharsets.UTF_8))).compact();
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private long report(String project, String state, int hours) {
        return jdbc.queryForObject("""
                insert into media.ingest_preflight_safe_report_records
                  (tenant_id, project_id, raw_media_product_id, lifecycle_state, expires_at, overall_decision, policy_decision)
                values ('local', ?, 'asset', ?, (now() at time zone 'UTC') + ? * interval '1 hour', 'ALLOW', 'ALLOW')
                returning id
                """, Long.class, project, state, hours);
    }

    @Test
    void onlyCurrentProjectReadersCanSeeLiveRecordsOrCountExpiredCandidates() throws Exception {
        jdbc.update("insert into identity.tenant(id,name,status,created_at) values ('local','Local','ACTIVE',now())");
        jdbc.update("insert into identity.account(id,issuer,subject,status,created_at) values ('reader','urn:media-platform:local-hmac','reader','ACTIVE',now())");
        jdbc.update("""
                insert into identity."user"(id,tenant_id,username,email,status,account_id,created_at)
                values ('reader','local','reader','reader@example.invalid','ACTIVE','reader',now())
                """);
        for (String scope : List.of("allowed", "other")) {
            jdbc.update("insert into identity.workspace(id,tenant_id,name,created_at,updated_at) values (?,'local',?,now(),now())", scope, scope);
            jdbc.update("insert into identity.project(id,tenant_id,workspace_id,name,status,created_at) values (?,'local',?,?,'ACTIVE',now())", scope, scope, scope);
        }
        jdbc.update("insert into identity.workspace_member(id,workspace_id,user_id,role,joined_at,updated_at) values ('member','allowed','reader','VIEWER',now(),now())");
        jdbc.update("insert into identity.role(id,role_key,name,scope,created_at) values ('r','report-reader','reader','WORKSPACE',now())");
        jdbc.update("insert into identity.permission(id,permission_key,name,created_at) values ('read','READ','read',now()) on conflict(permission_key) do nothing");
        jdbc.update("insert into identity.role_permission(id,role_id,permission_id,created_at) select 'rp','r',id,now() from identity.permission where permission_key='READ'");
        jdbc.update("insert into identity.user_role_assignment(id,tenant_id,workspace_id,user_id,role_id,created_at) values ('grant','local','allowed','reader','r',now())");

        long live = report("allowed", "RECORDED", 24);
        long expired = report("allowed", "EXPIRED", 24);
        long elapsed = report("allowed", "RECORDED", -24);
        long deleted = report("allowed", "DELETED", 24);
        long other = report("other", "RECORDED", 24);
        report("other", "RECORDED", -24);
        var before = jdbc.queryForList("select * from media.ingest_preflight_safe_report_records order by id");
        var paths = List.of(ROOT, ROOT + "/" + live, ROOT + "/retention/dry-run");
        clearInvocations(reports);
        for (String path : paths) {
            assertEquals(401, get(path, false).statusCode());
            assertEquals(403, get(path.replace("/local/", "/foreign/"), true).statusCode());
            assertEquals(403, get(path.replace("/allowed/", "/other/"), true).statusCode());
        }
        verifyNoInteractions(reports);
        var list = get(ROOT, true);
        assertEquals(200, list.statusCode());
        var response = json.readTree(list.body());
        assertEquals(1, response.path("totalCount").asInt());
        var row = response.path("items").get(0);
        assertTrue(row.path("recordId").isTextual());
        assertEquals(Long.toString(live), row.path("recordId").asText());
        assertFalse(row.has("uploadAttemptId"));
        assertEquals(200, get(ROOT + "/" + live, true).statusCode());
        assertEquals(400, get(ROOT + "?offset=-1", true).statusCode());
        assertEquals(0, json.readTree(get(ROOT + "?rawMediaProductId=other", true).body()).get("totalCount").asInt());
        for (long id : List.of(expired, elapsed, deleted, other)) {
            assertEquals(404, get(ROOT + "/" + id, true).statusCode());
        }
        var dry = get(ROOT + "/retention/dry-run", true);
        assertEquals(200, dry.statusCode());
        var summary = json.readTree(dry.body());
        assertEquals(1, summary.path("eligibleExpiredCount").asLong());
        assertEquals(1, summary.path("wouldDeleteCount").asInt());
        assertTrue(summary.path("safetyChecksPassed").asBoolean());
        // Reuse this real project grant to check the same read boundary on job explanations.
        var jobRoutes = jobExplanations();
        assertEquals(1, jdbc.update("delete from identity.user_role_assignment where id='grant'"));
        for (String path : jobRoutes) assertEquals(403, get(path, true).statusCode());
        clearInvocations(reports);
        for (String path : paths) assertEquals(403, get(path, true).statusCode());
        verifyNoInteractions(reports);
        assertEquals(before, jdbc.queryForList("select * from media.ingest_preflight_safe_report_records order by id"));
    }

    private List<String> jobExplanations() throws Exception {
        jdbc.update("""
                insert into render.render_job(id,project_id,tenant_id,timeline_snapshot_id,profile,status,
                    initiator_type,initiator_id,initiator_tenant_id,created_at)
                values ('job','allowed','local','snapshot','default_1080p','QUEUED','USER','reader','local',now())
                """);
        jdbc.update("""
                insert into render.unified_request_graph(graph_id,request_id,tenant_id,workspace_id,job_id,status,created_at)
                values ('graph','request','local','allowed','job','ACTIVE',now())
                """);
        jdbc.update("""
                insert into render.unified_graph_node(node_id,graph_id,type,subsystem,action,status,data,timestamp)
                values ('node','graph','ARTIFACT_NODE','internal-marker','hidden','SUCCESS','{"uri":"private-marker"}',now())
                """);
        var routes = List.of("/api/semantic/explain/job", "/api/semantic/explain/job/ai",
                "/api/semantic/status/job", "/api/semantic/cost/job");
        for (String path : routes) {
            assertEquals(401, get(path, false).statusCode());
            var response = get(path, true);
            assertEquals(200, response.statusCode(), path);
            assertEquals("job", json.readTree(response.body()).path("jobId").asText());
            for (String privateValue : List.of("private-marker", "internal-marker", "providerSummary", "artifactSummary")) {
                assertFalse(response.body().contains(privateValue));
            }
        }
        return routes;
    }
}
