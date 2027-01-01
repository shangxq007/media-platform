package com.example.platform.web.media;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.artifact.app.AssetIntegrityMetrics;
import com.example.platform.audit.app.ProblematicDataDetectionService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.render.app.timeline.TimelineAssetIntegrityScanner;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.api.revision.TimelineMaintenanceQueries;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class GlobalAssetIntegrityServiceTest {
    private final TimelineMaintenanceQueries queries = mock(TimelineMaintenanceQueries.class);
    private final TimelineAssetIntegrityScanner scanner = mock(TimelineAssetIntegrityScanner.class);
    private final AssetIntegrityMetrics metrics = mock(AssetIntegrityMetrics.class);
    private final ProblematicDataDetectionService detector = mock(ProblematicDataDetectionService.class);
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final TimelineProjectAuthorizationService access = mock(TimelineProjectAuthorizationService.class);
    private final AssetGovernanceController api = new AssetGovernanceController(
            new GlobalAssetIntegrityService(queries, scanner, metrics, detector, actors, access));
    private final CanonicalActor admin = CanonicalActor.user("admin", "t", Set.of("ADMIN"), "test");

    @AfterEach void clear() { TenantContext.clear(); }

    @Test void noEnumerationForUnauthenticatedOrOrdinaryOrForeignActors() {
        TenantContext.set("t");
        when(actors.resolveCurrentActor()).thenReturn(Optional.empty());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> api.scanGlobal(false)).getStatusCode());
        for (var actor : List.of(CanonicalActor.user("u", "t", Set.of(), "test"),
                CanonicalActor.user("u", "foreign", Set.of("ADMIN"), "test"),
                CanonicalActor.apiKey("key", "t", Set.of("ADMIN"), "test"))) {
            when(actors.resolveCurrentActor()).thenReturn(Optional.of(actor));
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                    () -> api.scanGlobal(true)).getStatusCode());
        }
        verifyNoInteractions(queries, access, scanner, detector, metrics);
    }

    @Test void secondProjectDenialPrecedesAllScansAndFindings() {
        TenantContext.set("t");
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(admin));
        when(queries.listProjectIdsWithSnapshots("t")).thenReturn(List.of("one", "two"));
        when(access.requireRead(eq("t"), anyString())).thenReturn(admin);
        when(access.requireWrite("t", "one")).thenReturn(admin);
        when(access.requireWrite("t", "two")).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> api.scanGlobal(true)).getStatusCode());
        verifyNoInteractions(scanner, detector, metrics);
    }

    @Test void recordsOnlyAgainstTheAuthorizedProjectAndEnumeratesOnce() {
        TenantContext.set("t");
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(admin));
        when(queries.listProjectIdsWithSnapshots("t")).thenReturn(List.of("p"));
        when(access.requireRead("t", "p")).thenReturn(admin);
        when(access.requireWrite("t", "p")).thenReturn(admin);
        var issue = new TimelineAssetIntegrityScanner.Finding("AST-001", "s", "a", "v/c", "missing");
        when(scanner.scanProject("t", "p")).thenReturn(
                new TimelineAssetIntegrityScanner.ScanResult("p", List.of(issue)));
        var report = api.scanGlobal(true);
        assertEquals(1, report.projectsScanned());
        assertEquals(1, report.findingCount());
        verify(queries).listProjectIdsWithSnapshots("t");
        verify(detector).detectAssetIntegrityFindings(eq("p"), eq("t"),
                argThat(items -> items.size() == 1 && "p".equals(items.getFirst().get("projectId"))));
        verifyNoMoreInteractions(queries, detector);
    }
}
