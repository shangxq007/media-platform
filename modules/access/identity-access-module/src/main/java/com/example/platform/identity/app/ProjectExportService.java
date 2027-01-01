package com.example.platform.identity.app;

import com.example.platform.identity.api.dto.*;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Service for creating project exports.
 * Exports metadata only after resolving the project through its authenticated read owner.
 */
@Service
public class ProjectExportService {

    private static final Logger log = LoggerFactory.getLogger(ProjectExportService.class);
    private final TenantProjectService tenantProjectService;
    private final AuditPort auditPort;

    public ProjectExportService(TenantProjectService tenantProjectService,
                                @Autowired(required = false) AuditPort auditPort) {
        this.tenantProjectService = tenantProjectService;
        this.auditPort = auditPort;
    }

    public ProjectExportResponse createExport(String tenantId, String projectId,
                                               ProjectExportRequest request) {
        assertTenantAccess(tenantId);

        ProjectResponse projectResp = tenantProjectService.getProject(tenantId, projectId);
        if (projectResp == null || !tenantId.equals(projectResp.tenantId())
                || !projectId.equals(projectResp.id())) {
            throw new IllegalArgumentException("Project not found");
        }
        if (request == null || !request.isSupported()) {
            throw new UnsupportedOperationException("Only metadata_only export is available");
        }

        String exportId = "exp_" + java.util.UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        String exportedBy = "tenant:" + tenantId;
        String mode = ProjectExportRequest.MODE_METADATA_ONLY;
        var response = new ProjectExportResponse(
                "project-export-v1", exportId, mode, now,
                buildManifest(exportId, now, exportedBy),
                buildProjectDto(projectResp),
                new ProjectExportAssetsDto("project-export-v1", mode, List.of(), null),
                new ProjectExportTimelineDto("project-export-v1", List.of(), 0),
                new ProjectExportRenderDto("project-export-v1", Map.of(), Map.of(), "v1"),
                new ProjectExportEffectsDto("project-export-v1", "v1", List.of()),
                new ProjectExportOutputsDto("project-export-v1", 0, List.of()),
                new ProjectExportAuditDto("project-export-v1",
                        "aud_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                        now, exportedBy, "PROJECT_EXPORT"));
        recordExportAudit(tenantId, projectId, response);
        return response;
    }

    private ProjectExportManifestDto buildManifest(String exportId, Instant now, String exportedBy) {
        String mode = ProjectExportRequest.MODE_METADATA_ONLY;
        return new ProjectExportManifestDto(
                "project-export-v1", "project-export-v1", exportId, mode, now, exportedBy,
                Map.of("minPlatformVersion", "1.0.0", "effectTaxonomyVersion", "v1",
                        "spatialPlanVersion", "v1", "otioSchema", "Timeline.1"),
                new ProjectExportSecurityDto(false, false, false, false,
                        true, true, true),
                new ProjectExportManifestAssetsDto(mode, 0, 0),
                Map.of("algorithm", "sha256", "file", "checksums/sha256sums.txt")
        );
    }

    private ProjectExportProjectDto buildProjectDto(ProjectResponse project) {
        return new ProjectExportProjectDto(
                project.id(), project.tenantId(), project.name(),
                project.description(), project.createdAt(), project.createdAt(),
                project.status() != null ? project.status() : "ACTIVE"
        );
    }

    private void recordExportAudit(String tenantId, String projectId, ProjectExportResponse response) {
        try {
            if (auditPort != null) {
                auditPort.record("TENANT", "PROJECT_EXPORT", "PROJECT_EXPORT",
                        "project", projectId,
                        Map.of("exportId", response.exportId(), "mode", response.exportMode(),
                                "tenantId", tenantId, "assetCount", response.assets().assets().size(),
                                "ttlSeconds", 0));
            }
        } catch (Exception e) {
            log.warn("Failed to record export audit event: {}", e.getClass().getSimpleName());
        }
    }

    private void assertTenantAccess(String tenantId) {
        String currentTenant = TenantContext.get();
        if (currentTenant == null || currentTenant.isBlank() || !currentTenant.equals(tenantId)) {
            throw new IllegalArgumentException("Project not found");
        }
    }
}
