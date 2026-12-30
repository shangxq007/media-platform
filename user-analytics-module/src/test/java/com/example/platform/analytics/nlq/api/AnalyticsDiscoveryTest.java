package com.example.platform.analytics.nlq.api;

import com.example.platform.analytics.nlq.api.dto.ReportCreateRequest;
import com.example.platform.analytics.nlq.api.dto.NlqExplainRequest;
import com.example.platform.analytics.nlq.api.dto.NlqPreviewRequest;
import com.example.platform.analytics.nlq.api.dto.NlqExecuteRequest;
import com.example.platform.analytics.nlq.app.*;
import com.example.platform.analytics.nlq.domain.QueryResult;
import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import com.example.platform.policy.featureflag.FeatureFlagService;
import com.example.platform.analytics.nlq.api.dto.ReportUpdateRequest;
import com.example.platform.analytics.nlq.domain.ReportExecution;
import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.example.platform.identity.api.workspace.WorkspaceQueries;
import com.example.platform.identity.api.workspace.WorkspaceResponse;
import static org.mockito.Mockito.*;

class AnalyticsDiscoveryTest {
    private final CanonicalActorResolver actors =
            () -> Optional.of(CanonicalActor.user("a", "t", Set.of("analyst"), "test"));

    @BeforeEach void bind() { TenantContext.set("t"); }
    @AfterEach void clear() { TenantContext.clear(); }

    @Test void listAndDetailRequireTheSameCanonicalPermission() {
        var port = mock(AuthorizationDecisionPort.class);
        var api = new NaturalLanguageQueryController(null, null, null, null, null,
                new QueryCatalogService(), null, mock(QueryAuditService.class), null, null, actors, port, null);
        when(port.decide(any())).thenReturn(AuthorizationDecision.deny("RBAC_DENY", "test"));
        assertEquals(0, api.listDatasets(null, null, List.of("analyst"), List.of("render.read")).get("total"));
        assertThrows(PlatformException.class, () -> api.getDataset("render_jobs_report_view", null));
        assertThrows(PlatformException.class, () -> api.listDatasets("b", null, null, null));
        when(port.decide(any())).thenAnswer(invocation -> {
            var req = invocation.<com.example.platform.shared.authorization.AuthorizationRequest>getArgument(0);
            assertEquals("a", req.actor().actorId());
            assertEquals("t", req.resource().tenantId());
            return "render.read".equals(req.action().permissionKey())
                    ? AuthorizationDecision.allow("test") : AuthorizationDecision.deny("RBAC_DENY", "test");
        });
        var listed = (List<?>) api.listDatasets("a", null, null, null).get("datasets");
        assertTrue(listed.contains(api.getDataset("render_jobs_report_view", null).get("dataset")));
        assertEquals(0, api.listDatasets(null, null, List.of("admin"), null).get("total"));
    }

    @Test void privateReportIsOnlyVisibleToItsAuthor() {
        var reports = mock(ReportDefinitionService.class);
        var api = new ReportController(reports, null, null, actors, null);
        var own = report("a");
        var peer = report("b");
        when(reports.listByTenant("t")).thenReturn(List.of(own, peer));
        when(reports.getById("t", "b")).thenReturn(Optional.of(peer));
        assertEquals(1, api.listReports(null, null, null).get("total"));
        assertThrows(PlatformException.class, () -> api.getReport("b"));
    }

    @Test void creationUsesTheAuthenticatedAuthorEvenWhenOmitted() {
        var reports = mock(ReportDefinitionService.class);
        var api = new ReportController(reports, null, null, actors, null);
        when(reports.create("t", null, "Title", "", List.of(), List.of(), "a", "PRIVATE", null))
                .thenReturn(report("a"));
        var wrong = new ReportCreateRequest("t", null, "Title", "", List.of(), List.of(), "b", "PRIVATE", null);
        assertThrows(PlatformException.class, () -> api.createReport(wrong));
        verifyNoInteractions(reports);
        var own = new ReportCreateRequest("t", null, "Title", "", List.of(), List.of(), null, "PRIVATE", null);
        assertEquals("a", api.createReport(own).get("createdBy"));
        verify(reports).create("t", null, "Title", "", List.of(), List.of(), "a", "PRIVATE", null);
    }

    @Test void privateReportWriteMustRespectTheSameObjectVisibilityAsDetail() {
        var reports = mock(ReportDefinitionService.class);
        var api = new ReportController(reports, null, null, actors, null);
        when(reports.getById("t", "b")).thenReturn(Optional.of(report("b")));
        var edit = new ReportUpdateRequest("changed", null, null, null, null, null);
        assertThrows(PlatformException.class, () -> api.updateReport("b", edit));
        assertThrows(PlatformException.class, () -> api.archiveReport("b"));
        verify(reports, times(2)).getById("t", "b");
        verifyNoMoreInteractions(reports);
    }

    @Test void workspaceReportUsesCurrentMembershipForBothListAndDetail() {
        var reports = mock(ReportDefinitionService.class);
        var workspaces = mock(WorkspaceQueries.class);
        var api = new ReportController(reports, null, null, actors, workspaces);
        var row = new ReportDefinition("r", "t", "w2", "View", "", List.of(), List.of(), "b",
                "WORKSPACE", null, Instant.EPOCH, Instant.EPOCH, false);
        when(reports.listByTenant("t")).thenReturn(List.of(row));
        when(reports.getById("t", "r")).thenReturn(Optional.of(row));
        var other = new WorkspaceResponse("w", "t", "Other", "", "plan", "ACTIVE", Instant.EPOCH, Instant.EPOCH);
        var own = new WorkspaceResponse("w2", "t", "Own", "", "plan", "ACTIVE", Instant.EPOCH, Instant.EPOCH);
        when(workspaces.listWorkspacesForUser("a")).thenReturn(List.of(other, own));
        assertEquals(1, api.listReports(null, null, null).get("total"));
        assertEquals("w2", api.getReport("r").get("workspaceId"));
        when(workspaces.listWorkspacesForUser("a")).thenReturn(List.of(other));
        assertEquals(0, api.listReports(null, null, null).get("total"));
        assertThrows(PlatformException.class, () -> api.getReport("r"));
        assertThrows(PlatformException.class, () -> api.archiveReport("r"));
        when(workspaces.listWorkspacesForUser("a")).thenThrow(new IllegalStateException("lookup failed"));
        assertThrows(IllegalStateException.class, () -> api.listReports(null, null, null));
    }

    private ReportDefinition report(String id) {
        return new ReportDefinition(id, "t", "w", "Test", "", List.of(), List.of(), id,
                "PRIVATE", null, Instant.EPOCH, Instant.EPOCH, false);
    }

    @Test void executionRequiresCurrentScopeAndUsesTheSameAuthorizedDefinition() {
        var reports = mock(ReportDefinitionService.class);
        var runs = mock(ReportExecutionService.class);
        var workspaces = mock(WorkspaceQueries.class);
        var api = new ReportController(reports, runs, null, actors, workspaces);
        var row = new ReportDefinition("r", "t", "w", "View", "", List.of(), List.of(), "b",
                "WORKSPACE", null, Instant.EPOCH, Instant.EPOCH, false);
        var workspace = new WorkspaceResponse("w", "t", "Own", "", "plan", "ACTIVE", Instant.EPOCH, Instant.EPOCH);
        when(reports.getById("t", "r")).thenReturn(Optional.of(row));
        when(workspaces.listWorkspacesForUser("a")).thenReturn(List.of(workspace));
        when(workspaces.getWorkspace("w")).thenReturn(workspace);
        when(runs.execute(same(row), eq("a"))).thenReturn(
                new ReportExecution("job", "r", "SUCCESS", 0, 0, null, Instant.EPOCH));
        assertEquals("job", api.executeReport("r", null, null, null, false).get("executionId"));
        verify(reports).getById("t", "r");
        verify(runs).execute(same(row), eq("a"));
        assertThrows(PlatformException.class, () -> api.executeReport("r", "a", "t", "other", false));
        assertThrows(PlatformException.class, () -> api.executeReport("r", "a", "t", "w", true));
        assertThrows(PlatformException.class, () -> api.executeReport("r", "b", null, null, false));
        assertThrows(PlatformException.class, () -> api.executeReport("r", null, "other", null, false));
        when(workspaces.listWorkspacesForUser("a")).thenReturn(List.of());
        assertThrows(PlatformException.class, () -> api.executeReport("r", null, null, null, false));
        when(reports.getById("t", "b")).thenReturn(Optional.of(report("b")));
        assertThrows(PlatformException.class, () -> api.executeReport("b", null, null, null, false));
        verifyNoMoreInteractions(runs);
    }

    @Test void draftAndExecutionCannotBorrowCallerClaimsOrAnotherIdentity() {
        var permission = mock(AuthorizationDecisionPort.class);
        when(permission.decide(any())).thenReturn(AuthorizationDecision.deny("RBAC_DENY", "test"));
        var flags = mock(FeatureFlagService.class);
        when(flags.isEnabled(eq("nlq.enabled"), eq("a"), anyMap(), eq(true))).thenReturn(true);
        var drafts = mock(SqlGenerationService.class);
        var runs = mock(QueryExecutionService.class);
        var audit = mock(QueryAuditService.class);
        var repository = mock(NlqJdbcRepository.class);
        var api = new NaturalLanguageQueryController(drafts, new SqlSafetyValidator(), new SqlScopeInjector(),
                new SqlCostEstimator(), runs, new QueryCatalogService(), new QueryHistoryService(repository), audit,
                null, flags, actors, permission, null);
        assertThrows(PlatformException.class, () -> api.preview(new NlqPreviewRequest(
                "test", "a", null, List.of("analyst"), List.of("render.read"))));
        assertThrows(PlatformException.class, () -> api.explain(new NlqExplainRequest(
                "test", "a", null, List.of("analyst"), List.of("render.read"))));
        assertThrows(PlatformException.class, () -> api.execute(
                new NlqExecuteRequest("SELECT 1 LIMIT 1", null, "b", null, null, false)));
        verifyNoInteractions(drafts, runs, repository);

        var failure = new QueryResult("qid", List.of(), List.of(), 0, false, 2, null, List.of(), List.of(), false);
        when(runs.execute(anyString(), anyMap(), anyInt(), anyInt())).thenReturn(failure);
        assertThrows(PlatformException.class, () -> api.execute(
                new NlqExecuteRequest("SELECT 1 LIMIT 1", "sensitive", null, null, null, false)));
        verify(repository).saveQueryHistory(argThat(item -> "qid".equals(item.queryId()) &&
                "a".equals(item.userId()) && "t".equals(item.tenantId()) &&
                item.questionRedacted() == null && "FAILED".equals(item.status())));
        verify(audit).auditExecute(eq("a"), eq("t"), eq("qid"), anyString(), eq(List.of()),
                eq(0), eq(2L), anyString(), eq("FAILED"));
    }
}
