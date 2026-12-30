package com.example.platform.identity.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.identity.api.dto.ProjectExportRequest;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.TenantContext;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProjectExportServiceTest {

    private final AuditPort audit = mock(AuditPort.class);
    private TenantProjectService projects;
    private ProjectExportService service;

    @BeforeEach
    void setUp() {
        projects = mock(TenantProjectService.class);
        service = new ProjectExportService(projects, audit);
        TenantContext.set("tenant-1");
        when(projects.getProject("tenant-1", "project-1")).thenReturn(new ProjectResponse(
                "project-1", "tenant-1", "Project", "Description", "ACTIVE", Instant.now()));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void metadataOnlyExportRemainsRedacted() {
        var response = service.createExport(
                "tenant-1", "project-1", new ProjectExportRequest("metadata_only", null));

        assertEquals("metadata_only", response.exportMode());
        assertFalse(response.manifest().security().containsSignedUrls());
        assertEquals(0, response.assets().assets().size());
        org.mockito.Mockito.verify(audit).record("TENANT", "PROJECT_EXPORT", "PROJECT_EXPORT",
                "project", "project-1", java.util.Map.of("exportId", response.exportId(),
                        "mode", "metadata_only", "tenantId", "tenant-1", "assetCount", 0, "ttlSeconds", 0));
    }

    @Test
    void absentTenantAndMismatchedProjectFailBeforeAudit() {
        var request = new ProjectExportRequest("metadata_only", null);
        TenantContext.clear();
        assertThrows(IllegalArgumentException.class, () -> service.createExport("tenant-1", "project-1", request));
        org.mockito.Mockito.verifyNoInteractions(projects, audit);
        TenantContext.set("tenant-1");
        when(projects.getProject("tenant-1", "project-1")).thenReturn(new ProjectResponse(
                "different", "tenant-1", "Other", "", "ACTIVE", Instant.now()));
        assertThrows(IllegalArgumentException.class, () -> service.createExport("tenant-1", "project-1", request));
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    @Test
    void unsupportedModesCannotSilentlyCreateMetadata() {
        for (String mode : java.util.List.of("linked_assets", "bundled_assets", "render_reproduction", "other")) {
            var request = new ProjectExportRequest(mode, null);
            assertFalse(request.isSupported());
            assertThrows(UnsupportedOperationException.class,
                    () -> service.createExport("tenant-1", "project-1", request));
        }
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    @Test
    void linkedAssetsFailsClosedWithoutAnExactArtifactScope() {
        assertThrows(UnsupportedOperationException.class, () -> service.createExport(
                "tenant-1", "project-1", new ProjectExportRequest("linked_assets", 3600)));
    }

    @Test
    void wrongTenantStillFailsBeforeModeEvaluation() {
        TenantContext.set("tenant-2");
        assertThrows(IllegalArgumentException.class, () -> service.createExport(
                "tenant-2", "project-1", new ProjectExportRequest("linked_assets", 3600)));
    }
}
