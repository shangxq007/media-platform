package com.example.platform.federation.nlq.api;

import com.example.platform.federation.nlq.app.QueryAuditService;
import com.example.platform.federation.nlq.app.QueryCatalogService;
import com.example.platform.federation.nlq.app.ReportDefinitionService;
import com.example.platform.federation.nlq.domain.ReportDefinition;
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
        when(reports.getById("b")).thenReturn(Optional.of(peer));
        assertEquals(1, api.listReports(null, null, null).get("total"));
        assertThrows(PlatformException.class, () -> api.getReport("b"));
    }

    private ReportDefinition report(String id) {
        return new ReportDefinition(id, "t", "w", "Test", "", List.of(), List.of(), id,
                "PRIVATE", null, Instant.EPOCH, Instant.EPOCH, false);
    }
}
