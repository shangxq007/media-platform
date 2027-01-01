package com.example.platform.identity.api;

import com.example.platform.identity.app.ProjectImportMetadataReadService;
import com.example.platform.identity.app.IdentitySurfaceAuthorization;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * REST API for reading imported project metadata.
 *
 * <p>Provides read-only access to persisted import metadata for preview purposes.
 * Does not modify runtime state or fetch any external resources.
 */
@RestController
@RequestMapping("/api/identity")
public class ProjectImportMetadataController {

    private final ProjectImportMetadataReadService readService;
    private final IdentitySurfaceAuthorization authorization;

    public ProjectImportMetadataController(ProjectImportMetadataReadService readService,
            IdentitySurfaceAuthorization authorization) {
        this.readService = readService;
        this.authorization = authorization;
    }

    /**
     * Get the latest imported metadata summary for a project.
     *
     * @param tenantId  target tenant
     * @param projectId target project
     * @return summary of latest import metadata, or 404 if none exists
     */
    @GetMapping("/tenants/{tenantId}/projects/{projectId}/import-metadata")
    public ResponseEntity<?> getLatestImportMetadata(
            @PathVariable String tenantId,
            @PathVariable String projectId) {

        // AUTH-UNPROTECTED-FIX-001: imported metadata is project-scoped; authorize before read.
        authorization.requireProjectRead(tenantId, projectId);

        return metadataResponse(readService.findLatestByProject(tenantId, projectId));
    }

    /**
     * Get imported metadata by import ID.
     *
     * @param tenantId target tenant
     * @param importId import identifier
     * @return summary of import metadata, or 404 if not found
     */
    @GetMapping("/tenants/{tenantId}/project-imports/{importId}/metadata")
    public ResponseEntity<?> getImportMetadataById(
            @PathVariable String tenantId,
            @PathVariable String importId) {

        authorization.requireTenantRead(tenantId);

        return metadataResponse(readService.findByImportId(tenantId, importId));
    }

    /**
     * Get detailed imported metadata for a project.
     *
     * @param tenantId  target tenant
     * @param projectId target project
     * @return detail of latest import metadata, or 404 if none exists
     */
    @GetMapping("/tenants/{tenantId}/projects/{projectId}/import-metadata/detail")
    public ResponseEntity<?> getLatestImportMetadataDetail(
            @PathVariable String tenantId,
            @PathVariable String projectId) {

        authorization.requireProjectRead(tenantId, projectId);

        return metadataResponse(readService.findLatestDetailByProject(tenantId, projectId));
    }

    /**
     * Get detailed imported metadata by import ID.
     *
     * @param tenantId target tenant
     * @param importId import identifier
     * @return detail of import metadata, or 404 if not found
     */
    @GetMapping("/tenants/{tenantId}/project-imports/{importId}/metadata/detail")
    public ResponseEntity<?> getImportMetadataDetailById(
            @PathVariable String tenantId,
            @PathVariable String importId) {

        authorization.requireTenantRead(tenantId);

        return metadataResponse(readService.findDetailByImportId(tenantId, importId));
    }

    private static <T> ResponseEntity<T> metadataResponse(Optional<T> metadata) {
        return metadata.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().header("X-Import-Metadata", "absent").build());
    }
}
