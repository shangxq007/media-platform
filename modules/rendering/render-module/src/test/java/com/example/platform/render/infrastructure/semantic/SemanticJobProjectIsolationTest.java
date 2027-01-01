package com.example.platform.render.infrastructure.semantic;

import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import com.example.platform.render.domain.RenderJobStatus;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import com.example.platform.identity.api.project.ProjectScope;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.AuthorizationDeniedException;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.render.app.RenderSurfaceAuthorization;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.render.infrastructure.RenderJobRepository;
import com.example.platform.render.infrastructure.unified.UnifiedGraphRepository;
import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * AUTH-UNPROTECTED-FIX-001 — {@code GET /api/semantic/*&#47;{jobId}} is addressed by {@code jobId}
 * alone, so the job's OWNING project (resolved from the persisted row) must authorize the request.
 *
 * <p>DB-backed: real {@link RenderJobRepository} against PostgreSQL with a canonical decision port
 * that authorizes project {@code prj_a} only. A semantic request for project B's job must be denied
 * BEFORE any graph is loaded; project A's job must clear the authorization gate.</p>
 */
class SemanticJobProjectIsolationTest extends PostgresTestContainerSupport {

    private static final String TENANT = "tenant-semantic";
    private static final String PROJECT_A = "prj_a";
    private static final String PROJECT_B = "prj_b";
    private static final String JOB_A = "rj_a";
    private static final String JOB_B = "rj_b";

    private static DataSource dataSource;
    private DSLContext dsl;

    private SemanticApi api;
    private UnifiedGraphRepository graphs;
    private java.sql.Connection connection;
    private final Set<String> authorizedProjects = new HashSet<>();
    private final CanonicalActor actor = CanonicalActor.user("user-1", TENANT, Set.of("EDITOR"), "test");

    @BeforeAll
    static void createSchema() {
        dataSource = createDataSource();
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() throws Exception {
        connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        dsl = DSL.using(connection, SQLDialect.POSTGRES);
        RenderTestSchemaFixture.truncate(dsl);
        RenderTestSchemaFixture.insertCanonicalProject(dsl, TENANT, PROJECT_A);
        RenderTestSchemaFixture.insertCanonicalProject(dsl, TENANT, PROJECT_B);
        RenderJobRepository repository = new RenderJobRepository(dsl);
        RenderInitiator initiator = RenderInitiator.restore(ActorType.USER, "user-1", TENANT);
        repository.create(new RenderJobKey(new Tenant(TENANT), new Project(PROJECT_A), new Job(JOB_A)), "snap_a", "default_1080p", RenderJobStatus.QUEUED, initiator,
                OffsetDateTime.now());
        repository.create(new RenderJobKey(new Tenant(TENANT), new Project(PROJECT_B), new Job(JOB_B)), "snap_b", "default_1080p", RenderJobStatus.QUEUED, initiator,
                OffsetDateTime.now());

        authorizedProjects.clear();
        authorizedProjects.add(PROJECT_A);
        TenantContext.set(TENANT);
        graphs = spy(new UnifiedGraphRepository(dsl));
        api = new SemanticApi(new NarrativeEngine(repository,
                new RenderSurfaceAuthorization(authorizationPort(), actorResolver()),
                (tenant, project) -> new ProjectScope(tenant, "space", project), graphs));
    }

    @AfterEach
    void clearTenantContext() throws Exception {
        TenantContext.clear();
        if (connection != null) {
            try (var owned = connection) {
                owned.rollback();
            }
        }
    }

    @Test
    void jobInAuthorizedProjectClearsTheAuthorizationGate() {
        // No graph is saved, so the call must fail AFTER authorization (a non-authorization error).
        RuntimeException failure = assertThrows(RuntimeException.class, () -> api.explain(JOB_A));
        assertFalse(failure instanceof AuthorizationDeniedException,
                "project A's job must not be denied by authorization: " + failure);
    }

    @Test
    void jobInOtherProjectIsDeniedBeforeAnyGraphLoad() {
        assertThrows(AuthorizationDeniedException.class, () -> api.explain(JOB_B));
        assertThrows(AuthorizationDeniedException.class, () -> api.explainForAi(JOB_B));
        assertThrows(AuthorizationDeniedException.class, () -> api.getStatus(JOB_B));
        assertThrows(AuthorizationDeniedException.class, () -> api.getCostExplanation(JOB_B));
        verifyNoInteractions(graphs);
    }

    @Test
    void unknownJobFailsClosed() {
        assertThrows(IllegalArgumentException.class, () -> api.explain("rj_missing"));
    }

    private void graph(String graph, String tenant, String workspace) {
        dsl.execute("""
                insert into render.unified_request_graph
                    (graph_id,request_id,tenant_id,workspace_id,job_id,status,created_at)
                values (?,?,?,?,?,'FAILED',now())
                """, graph, "request-" + graph, tenant, workspace, JOB_A);
    }

    private void assertUnavailable() {
        assertThrows(IllegalArgumentException.class, () -> api.explain(JOB_A));
        assertThrows(IllegalArgumentException.class, () -> api.explainForAi(JOB_A));
        assertThrows(IllegalArgumentException.class, () -> api.getStatus(JOB_A));
        assertThrows(IllegalArgumentException.class, () -> api.getCostExplanation(JOB_A));
    }

    @Test
    void foreignUnboundAndAmbiguousHistoryIsNeverSelected() {
        graph("g", "foreign", "space");
        assertUnavailable();
        dsl.execute("update render.unified_request_graph set tenant_id=?, workspace_id=null where graph_id='g'", TENANT);
        assertUnavailable();
        dsl.execute("update render.unified_request_graph set workspace_id='other' where graph_id='g'");
        assertUnavailable();
        graph("second", TENANT, "space");
        assertUnavailable();
        dsl.execute("update render.unified_request_graph set workspace_id='space' where graph_id='g'");
        assertUnavailable();
    }

    @Test
    void allSurfacesReadOnlyNeutralFactsAndNeverTreatAdmissionAsAPrice() throws Exception {
        graph("g", TENANT, "space");
        String privateData = """
                {"selectedProvider":"internal-marker","uri":"private-marker","reasonCode":"private-marker",
                 "denyReason":"private-marker","estimatedCost":123}
                """;
        for (String kind : java.util.List.of("PROVIDER_DECISION_NODE", "COMMERCIAL_DECISION_NODE",
                "POLICY_DECISION_NODE", "ARTIFACT_NODE")) {
            dsl.execute("""
                    insert into render.unified_graph_node(node_id,graph_id,type,subsystem,action,status,data,timestamp)
                    values (?, 'g', ?, 'internal-marker', 'internal-marker', ?, ?, now())
                    """, kind, kind, kind.startsWith("COMMERCIAL") ? "DENIED" : "SUCCESS", privateData);
        }
        var response = api.explain(JOB_A);
        assertEquals(4, response.viewModel().executionSummary().stepCount());
        assertEquals("Failed", api.getStatus(JOB_A).status());
        assertNull(response.costExplanation());
        var cost = api.getCostExplanation(JOB_A);
        assertNull(cost.estimatedCost());
        assertNull(cost.actualCost());
        assertNull(cost.currency());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (Object output : java.util.List.of(response, api.explainForAi(JOB_A), api.getStatus(JOB_A), cost)) {
            var body = json.writeValueAsString(output);
            for (String forbidden : java.util.List.of("internal-marker", "private-marker", "providerName",
                    "providerSummary", "artifactSummary", "automatically retry", "123")) {
                assertFalse(body.contains(forbidden), forbidden);
            }
        }
        for (var state : java.util.Map.of("ACTIVE", "Rejected", "COMPLETED", "Completed successfully",
                "CANCELLED", "Cancelled").entrySet()) {
            dsl.execute("update render.unified_request_graph set status=? where graph_id='g'", state.getKey());
            assertEquals(state.getValue(), api.getStatus(JOB_A).status());
        }
        dsl.execute("update render.unified_request_graph set status='ACTIVE' where graph_id='g'");
        dsl.execute("update render.unified_graph_node set status='ALLOWED' where status='DENIED' and graph_id='g'");
        assertEquals("In progress", api.getStatus(JOB_A).status());
        assertEquals(4, dsl.fetchCount(dsl.selectOne().from("render.unified_graph_node")
                .where("graph_id='g' and data=?", privateData)));
        authorizedProjects.clear();
        assertThrows(AuthorizationDeniedException.class, () -> api.getStatus(JOB_A));
    }

    // ── collaborators ───────────────────────────────────────────────────────

    private AuthorizationDecisionPort authorizationPort() {
        return (AuthorizationRequest request) -> authorizedProjects.contains(request.resource().projectId())
                ? AuthorizationDecision.allow("TEST_ALLOW")
                : AuthorizationDecision.deny("TEST_DENY", "TEST", "project not authorized");
    }

    private CanonicalActorResolver actorResolver() {
        return () -> Optional.of(actor);
    }
}
