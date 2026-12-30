package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.artifact.domain.ArtifactStatus;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;


/**
 * GCR-2 (ARTIFACT_AUTHORITY_CONTRACT_V1 C13/C14): Artifact-owned lifecycle
 * service. Delete checks FAIL CLOSED on historical pin protection
 * (PINNED_ARTIFACT_LOGICAL_DELETE_FAILS_CLOSED_V1): a pinned Artifact cannot be
 * tombstoned/deleted, and its last usable replica cannot be deleted. Historical Timeline registry entries cannot authorize physical deletion.
 */
@Service
public class ArtifactLifecycleService {

    private final ArtifactCatalogService catalogService;
    private final ArtifactRepository canonicalArtifactRepository;
    private final ArtifactPinRepository pinRepository;

    public ArtifactLifecycleService(
            ArtifactCatalogService catalogService,
            ArtifactRepository canonicalArtifactRepository,
            ArtifactPinRepository pinRepository) {
        this.catalogService = catalogService;
        this.canonicalArtifactRepository = canonicalArtifactRepository;
        this.pinRepository = pinRepository;
    }

    public DeleteCheckResult deleteCheck(String tenantId, String projectId, String artifactId) {
        requireTenantId(tenantId);
        requireProjectId(projectId);
        // AUTH-ARTIFACT-BOUNDARY-FIX-002: resolve the Artifact WITHIN the authorized
        // project so the caller-supplied projectId is bound to the addressed resource.
        ArtifactCatalogEntry artifact = catalogService.findArtifact(tenantId, projectId, artifactId)
                .orElseThrow(() -> ArtifactLifecycleErrors.notFound(artifactId));

        // C14: historical pin protection — pinned Artifact cannot be logically deleted.
        if (pinRepository.isPinned(tenantId, artifactId)) {
            return new DeleteCheckResult(artifactId, artifact.projectId(), false,
                    List.of(Map.of("reason", "PINNED_BY_HISTORICAL_REVISION",
                            "detail", "Artifact is protected by a historical revision pin")));
        }

        var references = new ArrayList<>(catalogService.findRelationReferences(tenantId, artifactId));
        if (canonicalArtifactRepository.hasDeliveryReference(tenantId, projectId, artifactId)) {
            references.add(Map.of("reason", "REFERENCED_BY_DELIVERY"));
        }
        return new DeleteCheckResult(artifactId, artifact.projectId(), references.isEmpty(), List.copyOf(references));
    }

    /**
     * Replica deletion check: deleting the LAST usable replica of a PINNED
     * Artifact is rejected (PINNED_LAST_USABLE_REPLICA_DELETE_FAILS_CLOSED_V1).
     * Non-last replica deletion of pinned artifacts is conservatively rejected
     * (bounded lifecycle policy — full replica lifecycle is out of scope).
     */
    public ReplicaDeleteCheckResult replicaDeleteCheck(
            String tenantId, String projectId, String artifactId, String replicaId) {
        requireTenantId(tenantId);
        requireProjectId(projectId);
        if (catalogService.findArtifact(tenantId, projectId, artifactId).isEmpty()) {
            throw ArtifactLifecycleErrors.notFound(artifactId);
        }
        boolean pinned = pinRepository.isPinned(tenantId, artifactId);
        if (!pinned && canonicalArtifactRepository.hasDeliveryReference(tenantId, projectId, artifactId)) {
            return new ReplicaDeleteCheckResult(artifactId, replicaId, false, "REFERENCED_BY_DELIVERY");
        }
        if (!pinned) {
            return new ReplicaDeleteCheckResult(artifactId, replicaId, true, "UNPINNED");
        }
        long replicaCount = canonicalArtifactRepository.countReplicas(tenantId, artifactId);
        if (replicaCount <= 1) {
            return new ReplicaDeleteCheckResult(artifactId, replicaId, false,
                    "PINNED_LAST_USABLE_REPLICA");
        }
        // Conservative bounded policy: pinned artifacts keep all replicas.
        return new ReplicaDeleteCheckResult(artifactId, replicaId, false,
                "PINNED_MULTI_REPLICA_CONSERVATIVE");
    }

    public ArtifactCatalogEntry tombstone(String tenantId, String projectId, String artifactId) {
        requireTenantId(tenantId);
        requireProjectId(projectId);
        ArtifactCatalogEntry artifact = requireActiveCatalogEntry(tenantId, projectId, artifactId);
        DeleteCheckResult check = deleteCheck(tenantId, projectId, artifactId);
        if (!check.deletable()) {
            throw ArtifactLifecycleErrors.stillReferenced(artifactId);
        }
        Instant now = Instant.now();
        if (!canonicalArtifactRepository.markDeleting(tenantId, projectId, artifactId, now)) {
            throw ArtifactLifecycleErrors.stillReferenced(artifactId);
        }
        return new ArtifactCatalogEntry(
                artifact.id(), artifact.renderJobId(), artifact.projectId(),
                artifact.format(), artifact.resolution(), artifact.duration(), artifact.sizeBytes(),
                artifact.checksum(), ArtifactStatus.TOMBSTONED, now, artifact.createdAt());
    }

    private ArtifactCatalogEntry requireActiveCatalogEntry(String tenantId, String projectId, String artifactId) {
        java.util.Optional<ArtifactCatalogEntry> found =
                catalogService.findArtifact(tenantId, projectId, artifactId);
        if (found.isEmpty()) {
            throw ArtifactLifecycleErrors.notFound(artifactId);
        }
        ArtifactCatalogEntry artifact = found.get();
        if (artifact.status() == ArtifactStatus.TOMBSTONED || artifact.status() == ArtifactStatus.PURGED) {
            throw ArtifactLifecycleErrors.tombstoned(artifactId);
        }
        return artifact;
    }

    private static void requireTenantId(String tenantId) {
        if (tenantId == null || tenantId.isBlank() || "*".equals(tenantId)) {
            throw new IllegalArgumentException("explicit tenantId is required");
        }
    }

    private static void requireProjectId(String projectId) {
        if (projectId == null || projectId.isBlank() || "*".equals(projectId)) {
            throw new IllegalArgumentException("explicit projectId is required");
        }
    }

    public record DeleteCheckResult(String artifactId, String projectId, boolean deletable,
            List<Map<String, Object>> references) {}

    public record ReplicaDeleteCheckResult(String artifactId, String replicaId, boolean deletable,
            String reason) {}
}
