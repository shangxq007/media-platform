package com.example.platform.identity.app;

import com.example.platform.identity.api.dto.*;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Service for executing project imports from export packages.
 *
 * <p>Currently supports {@code shell_only} mode which creates a project shell
 * with metadata but does NOT download signed URLs, copy media, or register artifacts.
 *
 * <p>Security:
 * <ul>
 *   <li>Tenant boundary enforced via {@code assertTenantAccess}</li>
 *   <li>Zip contents treated as untrusted</li>
 *   <li>Source project metadata used for naming only, not for permissions</li>
 *   <li>No signed URLs downloaded or persisted</li>
 *   <li>No storageUri written to response or audit</li>
 * </ul>
 */
@Service
public class ProjectImportExecuteService {

    private static final Logger log = LoggerFactory.getLogger(ProjectImportExecuteService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SUPPORTED_SCHEMA_VERSION = "project-export-v1";
    private static final String MODE_SHELL_ONLY = "shell_only";

    private final TenantProjectService tenantProjectService;
    private final ProjectRepository projectRepository;
    private final ProjectImportMetadataRepository metadataRepository;
    private final MetadataScrubber metadataScrubber;
    private final AuditPort auditPort;

    public ProjectImportExecuteService(TenantProjectService tenantProjectService,
                                       ProjectRepository projectRepository,
                                       ProjectImportMetadataRepository metadataRepository,
                                       MetadataScrubber metadataScrubber,
                                       @Autowired(required = false) AuditPort auditPort) {
        this.tenantProjectService = tenantProjectService;
        this.projectRepository = projectRepository;
        this.metadataRepository = metadataRepository;
        this.metadataScrubber = metadataScrubber;
        this.auditPort = auditPort;
    }

    /**
     * Result of import execution.
     */
    public record ImportExecuteResult(
            String importId,
            String targetProjectId,
            String mode,
            ProjectImportAssetSummaryDto assetSummary,
            List<ProjectImportAssetMappingDto> assetMappings,
            List<ImportPreviewIssueDto> warnings,
            ImportMetadataSummaryDto metadata
    ) {}

    /**
     * Execute a shell_only import: create a project shell from export package metadata.
     *
     * <p>Does NOT download signed URLs, copy media, or register artifacts.
     * All assets are marked as needs_upload in the response.
     *
     * <p>Transactional: project creation, asset mapping, and audit all occur in one transaction.
     * If any step fails, the transaction rolls back and no project shell is left behind.
     *
     * <p>Audit failure policy: audit recording failures are caught and logged but do NOT
     * fail the import. The shell import is still considered succeeded if the project was created.
     * This follows the existing audit pattern where audit is best-effort.
     *
     * @param tenantId      target tenant
     * @param workspaceId   explicit destination checked by the project owner
     * @param importName    optional project name override
     * @param exportPackage parsed export package from zip
     * @return import execution result with project shell and asset mapping skeleton
     */
    @Transactional
    public ImportExecuteResult executeShellImport(String tenantId, String workspaceId, String importName,
                                                    ProjectExportPackageDto exportPackage) {
        assertTenantAccess(tenantId);

        String importId = ("imp_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        String sourceProjectId = exportPackage.project() != null ? exportPackage.project().projectId() : null;
        String projectId = null;

        try {
            // Validate schema version
            validateSchemaVersion(exportPackage);

            // Create project shell
            String projectName = determineProjectName(importName, exportPackage);
            String projectDesc = exportPackage.project() != null ? exportPackage.project().description() : "";
            CreateProjectRequest createReq = new CreateProjectRequest(projectName, safeDescription(projectDesc), workspaceId);
            ProjectResponse created = tenantProjectService.createProject(tenantId, createReq);
            projectId = created.id();

            log.info("Created project shell: tenant={} projectId={}", tenantId, projectId);

            // Build asset mapping skeleton (all assets need upload)
            List<ImportPreviewIssueDto> warnings = new ArrayList<>();
            List<ProjectImportAssetMappingDto> assetMappings = new ArrayList<>();

            List<ProjectExportAssetDto> assets = exportPackage.assets() != null
                    && exportPackage.assets().assets() != null
                    ? exportPackage.assets().assets() : List.of();
            int totalAssets = assets.size();

            for (ProjectExportAssetDto asset : assets) {
                assetMappings.add(new ProjectImportAssetMappingDto(
                        asset.assetId(),
                        null,  // no target asset ID yet
                        "needs_upload"
                ));

                // Warn about missing checksum
                if (asset.checksum() == null || asset.checksum().isBlank()) {
                    warnings.add(new ImportPreviewIssueDto("MISSING_CHECKSUM", "warning",
                            "Asset '" + asset.assetId() + "' has no checksum — cannot verify integrity",
                            null));
                }
            }

            // Analyze effects for unsupported warnings
            if (exportPackage.render() != null && exportPackage.render().renderPlan() != null) {
                List<Map<String, Object>> ops = (List<Map<String, Object>>) exportPackage.render()
                        .renderPlan().getOrDefault("operations", List.of());
                for (Map<String, Object> op : ops) {
                    String effectKey = (String) op.get("effectKey");
                    if (effectKey != null && !ProjectImportPreviewService.KNOWN_EFFECT_KEYS.contains(effectKey)) {
                        warnings.add(new ImportPreviewIssueDto("UNSUPPORTED_EFFECT", "warning",
                                "Effect '" + effectKey + "' is not in the known taxonomy",
                                "This effect may not be available in the target environment."));
                    }
                }
            }

            // Build asset summary
            ProjectImportAssetSummaryDto assetSummary = new ProjectImportAssetSummaryDto(
                    totalAssets, 0, totalAssets, 0, 0);

            ImportMetadataSummaryDto metadata;
            try {
                var render = exportPackage.render();
                String timelineJson = scrubJson(exportPackage.timeline());
                String renderPlanJson = scrubJson(render == null ? null : render.renderPlan());
                String spatialPlanJson = scrubJson(render == null ? null : render.spatialPlan());
                // The archive reader has no separate taxonomy or applied-effects input.
                metadata = new ImportMetadataSummaryDto(timelineJson != null, renderPlanJson != null,
                        spatialPlanJson != null, false);
                String assetMappingJson = buildAssetMappingJson(assetMappings);

                // Save import metadata record
                ProjectImportMetadataRepository.MetadataRecord metadataRecord =
                        new ProjectImportMetadataRepository.MetadataRecord(
                                ("imp-meta_" + java.util.UUID.randomUUID().toString().replace("-", "")),
                                tenantId,
                                projectId,
                                importId,
                                sourceProjectId,
                                exportPackage.manifest() != null ? exportPackage.manifest().exportId() : null,
                                exportPackage.schemaVersion(),
                                timelineJson,
                                null, // timelineOtioJson - not implemented yet
                                renderPlanJson,
                                spatialPlanJson,
                                null, // exportProfilesJson - not implemented yet
                                null, null, // effect taxonomy and applied effects
                                assetMappingJson,
                                java.time.Instant.now()
                        );
                metadataRepository.save(metadataRecord);

            } catch (Exception metadataEx) {
                throw new RuntimeException("Metadata persistence failed", metadataEx);
            }

            recordImportAudit(importId, tenantId, projectId, sourceProjectId, totalAssets, warnings.size(), metadata);
            return new ImportExecuteResult(importId, projectId, MODE_SHELL_ONLY,
                    assetSummary, assetMappings, warnings, metadata);

        } catch (Exception e) {
            // Rollback: delete the project shell if it was created
            // Note: @Transactional will also rollback, but we explicitly delete to handle
            // cases where the transaction boundary might be different
            if (projectId != null) {
                log.error("Import failed, rolling back project shell: projectId={}", projectId, e);
                try {
                    projectRepository.deleteById(projectId);
                    log.info("Successfully rolled back project shell: projectId={}", projectId);
                } catch (Exception rollbackEx) {
                    log.error("Failed to rollback project shell: projectId={}", projectId, rollbackEx);
                }
            }
            throw e;
        }
    }

    private String determineProjectName(String importName, ProjectExportPackageDto pkg) {
        if (importName != null && !importName.isBlank()) {
            return importName;
        }
        if (pkg.project() != null && pkg.project().name() != null && !pkg.project().name().isBlank()) {
            return pkg.project().name() + " (Imported)";
        }
        return "Imported Project";
    }

    private String safeDescription(String desc) {
        if (desc == null) return "";
        // Truncate to 500 chars, strip any URLs
        String safe = desc.replaceAll("https?://[^\\s]+", "[url]");
        return safe.length() > 500 ? safe.substring(0, 500) : safe;
    }

    private void validateSchemaVersion(ProjectExportPackageDto pkg) {
        String v = pkg.schemaVersion();
        if (v == null) {
            throw new IllegalArgumentException("Export package is missing schemaVersion.");
        }
        if (!SUPPORTED_SCHEMA_VERSION.equals(v)) {
            throw new IllegalArgumentException(
                    "Unsupported schema version: " + v + ". Expected: " + SUPPORTED_SCHEMA_VERSION);
        }
    }

    private String buildAssetMappingJson(List<ProjectImportAssetMappingDto> assets)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        Map<String, String> mapping = new LinkedHashMap<>();
        for (var asset : assets) {
            mapping.put(asset.sourceAssetId(), asset.status());
        }
        return MAPPER.writeValueAsString(mapping);
    }

    private String scrubJson(Object value) throws com.fasterxml.jackson.core.JsonProcessingException {
        return value == null ? null : metadataScrubber.scrub(MAPPER.writeValueAsString(value));
    }

    private void recordImportAudit(String importId, String tenantId, String projectId, String sourceProjectId,
                                   int assetCount, int warningsCount, ImportMetadataSummaryDto metadata) {
        if (auditPort == null) return;
        // Only fixed fields and validated identifiers cross the audit boundary.
        String source = sourceProjectId != null && sourceProjectId.matches("[A-Za-z0-9_.-]{1,64}")
                ? sourceProjectId : "";
        try {
            auditPort.record("TENANT", "PROJECT_IMPORT_SHELL", "PROJECT_IMPORT", "project", projectId, Map.ofEntries(
                    Map.entry("importId", importId), Map.entry("mode", MODE_SHELL_ONLY),
                    Map.entry("tenantId", tenantId), Map.entry("sourceProjectId", source),
                    Map.entry("schemaVersion", SUPPORTED_SCHEMA_VERSION), Map.entry("status", "SUCCEEDED"),
                    Map.entry("assetCount", assetCount), Map.entry("needsUploadCount", assetCount),
                    Map.entry("warningsCount", warningsCount), Map.entry("metadataPersisted", true),
                    Map.entry("timelinePresent", metadata.timelinePersisted()),
                    Map.entry("renderPlanPresent", metadata.renderPlanPersisted()),
                    Map.entry("spatialPlanPresent", metadata.spatialPlanPersisted()),
                    Map.entry("effectMetadataPresent", metadata.effectMetadataPersisted()),
                    Map.entry("rollbackAttempted", false), Map.entry("rollbackSucceeded", false)));
        } catch (RuntimeException e) {
            log.warn("Failed to record import shell audit for {}", importId);
        }
    }

    private void assertTenantAccess(String tenantId) {
        String currentTenant = TenantContext.get();
        if (currentTenant == null || currentTenant.isBlank() || !currentTenant.equals(tenantId)) {
            throw new IllegalArgumentException("Resource not found for tenant: " + tenantId);
        }
    }
}
