package com.example.platform.identity.api;

import com.example.platform.identity.api.dto.*;
import com.example.platform.identity.app.ProjectExportService;
import com.example.platform.identity.app.ProjectExportZipPackagingService;
import com.example.platform.identity.app.IdentitySurfaceAuthorization;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * REST API for project export operations.
 *
 * <p>Only project metadata can be exported. Private media is retrieved separately.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code POST /tenants/{tenantId}/projects/{projectId}/exports} — JSON export</li>
 *   <li>{@code POST /tenants/{tenantId}/projects/{projectId}/exports/archive} — zip download</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/identity")
public class ProjectExportController {

    private static final Pattern SAFE_FILENAME = Pattern.compile("[^a-zA-Z0-9._-]");

    /**
     * Sanitize a filename for Content-Disposition header.
     * Removes path traversal sequences and unsafe characters.
     */
    private static String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) return "unknown";
        String safe = SAFE_FILENAME.matcher(name).replaceAll("_");
        safe = safe.replace("..", "_");
        safe = safe.replaceAll("^[._]+|[._]+$", "");
        return safe.isEmpty() ? "unknown" : safe;
    }

    private final ProjectExportService projectExportService;
    private final ProjectExportZipPackagingService zipPackagingService;
    private final IdentitySurfaceAuthorization projectAuthorization;

    public ProjectExportController(ProjectExportService projectExportService,
                                    ProjectExportZipPackagingService zipPackagingService,
                                    IdentitySurfaceAuthorization projectAuthorization) {
        this.projectExportService = projectExportService;
        this.zipPackagingService = zipPackagingService;
        this.projectAuthorization = projectAuthorization;
    }

    /**
     * Create a project export (JSON response).
     */
    @PostMapping("/tenants/{tenantId}/projects/{projectId}/exports")
    public ResponseEntity<?> createExport(
            @PathVariable String tenantId,
            @PathVariable String projectId,
            @RequestBody(required = false) ProjectExportRequest request) {

        projectAuthorization.requireProjectRead(tenantId, projectId);
        if (request == null || request.mode() == null || request.mode().isBlank()) {
            request = new ProjectExportRequest(ProjectExportRequest.MODE_METADATA_ONLY, null);
        }
        return export(tenantId, projectId, request, false);
    }

    /** ZIP downloads require an explicit export mode. */
    @PostMapping("/tenants/{tenantId}/projects/{projectId}/exports/archive")
    public ResponseEntity<?> createExportArchive(
            @PathVariable String tenantId,
            @PathVariable String projectId,
            @RequestBody ProjectExportRequest request) {
        projectAuthorization.requireProjectRead(tenantId, projectId);
        if (request == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "missing_request", "message", "Request body is required."));
        }
        if (request.mode() == null || request.mode().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "missing_mode", "message", "Export mode is required. Supported: metadata_only"));
        }
        return export(tenantId, projectId, request, true);
    }

    private ResponseEntity<?> export(String tenantId, String projectId, ProjectExportRequest request,
                                     boolean archive) {
        if (!request.isSupported() && !request.isLinkedAssets()) {
            return unavailable("unsupported_export_mode");
        }
        Integer ttl = request.signedUrlTtlSeconds();
        if (request.isLinkedAssets() && ttl != null && ttl > 86400) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "invalid_ttl", "message", "signedUrlTtlSeconds must be <= 86400 (24 hours).",
                    "maxTtlSeconds", 86400));
        }
        ProjectExportResponse exportResponse;
        try {
            exportResponse = projectExportService.createExport(tenantId, projectId, request);
        } catch (UnsupportedOperationException e) {
            return unavailable("not_implemented");
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "error", "project_not_found", "message", "Project not found."));
        }
        if (!archive) return ResponseEntity.ok(exportResponse);

        try {
            byte[] zipBytes = zipPackagingService.packageMetadataOnly(exportResponse);
            // Sanitize filename: only alphanumeric, dots, dashes, underscores
            String safeProjectId = sanitizeFilename(projectId);
            String safeExportId = sanitizeFilename(exportResponse.exportId());
            String filename = "project-export-" + safeProjectId + "-" + safeExportId + ".zip";

            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/zip"))
                    .contentLength(zipBytes.length)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + filename + "\"")
                    .body(zipBytes);
        } catch (IOException e) {
            return ResponseEntity.status(500).body(Map.of(
                    "error", "packaging_failed",
                    "message", "Failed to create export archive."
            ));
        }
    }

    private static ResponseEntity<?> unavailable(String error) {
        return ResponseEntity.status(501).body(Map.of(
                "error", error, "message", "Only metadata_only export is available.",
                "supportedModes", List.of(ProjectExportRequest.MODE_METADATA_ONLY)));
    }

    /**
     * Get export status (placeholder for async export in future versions).
     */
    @GetMapping("/tenants/{tenantId}/projects/{projectId}/exports/{exportId}")
    public ResponseEntity<Void> getExportStatus() {
        return ResponseEntity.notFound().build();
    }
}
