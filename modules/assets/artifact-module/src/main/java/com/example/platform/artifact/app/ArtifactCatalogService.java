package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * GCR-2 (ARTIFACT_AUTHORITY_CONTRACT_V1 C6/C16): Artifact catalog is a
 * read-only lifecycle projection. Canonical creation routes directly through
 * the typed commit service; this projection has no registration or fallback
 * storage and cannot become a second Artifact authority.
 */
@Service
public class ArtifactCatalogService {

    private static final Logger log = LoggerFactory.getLogger(ArtifactCatalogService.class);

    private final ArtifactCatalogRepository artifactRepository;
    private final ArtifactRelationRepository relationRepository;

    public ArtifactCatalogService(
            ArtifactCatalogRepository artifactRepository,
            ArtifactRelationRepository relationRepository) {
        this.artifactRepository = artifactRepository;
        this.relationRepository = relationRepository;
        log.info("ArtifactCatalogService initialized as a read-only lifecycle projection");
    }

    public Map<String, Object> overview(String tenantId, String projectId) {
        return Map.of(
                "authority", "artifact",
                "capability", "catalog",
                "status", "active",
                "description", "ArtifactCatalogEntry projection over canonical Artifact persistence.",
                "artifactCount", artifactRepository.countInProject(tenantId, projectId),
                "persistent", true);
    }

    public Optional<ArtifactCatalogEntry> findArtifact(String tenantId, String id) {
        return artifactRepository.findById(tenantId, id);
    }

    /**
     * PROJECT-SCOPED lookup (AUTH-ARTIFACT-BOUNDARY-FIX-002): binds the authorized
     * project to the addressed Artifact. Returns empty when the Artifact is not in
     * that project, so the caller fails closed instead of acting cross-project.
     */
    public Optional<ArtifactCatalogEntry> findArtifact(String tenantId, String projectId, String id) {
        return artifactRepository.findByIdAndProject(tenantId, projectId, id);
    }

    public Optional<ArtifactCatalogEntry> observationSource(String tenantId, String projectId, String id) {
        return artifactRepository.observationSource(tenantId, projectId, id);
    }

    public Map<String, String> confirmObservationPins(String tenant, String project, Map<String, String> requested) {
        return artifactRepository.confirmObservationPins(tenant, project, requested);
    }

    /** Hold the exact committed source stable until the observation transaction ends. */
    public ArtifactCatalogEntry lockObservationSource(String tenant, String project, String id, String digest) {
        return artifactRepository.lockObservationSource(tenant, project, id, digest)
                .orElseThrow(() -> new IllegalArgumentException("Observation source unavailable"));
    }

    public List<Map<String, Object>> findRelationReferences(String tenantId, String artifactId) {
        return relationRepository.findReferenceMapsScopedToTenant(tenantId, artifactId);
    }
}
