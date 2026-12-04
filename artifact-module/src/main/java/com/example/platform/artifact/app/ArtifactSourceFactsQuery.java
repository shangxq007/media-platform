package com.example.platform.artifact.app;

import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.Optional;

/** Artifact-owned source structure, bound to tenant, project, identity, and exact digest. */
public interface ArtifactSourceFactsQuery {
    Optional<ArtifactSourceFacts> find(String tenantId, String projectId, ArtifactId artifactId, ContentDigest digest);
    /** Formal delivery must be able to read the exact revision-pinned source bytes. */
    default void requireOriginal(String tenant,String project,ArtifactId id,ContentDigest digest) {
        if (find(tenant,project,id,digest).isEmpty()) throw new IllegalArgumentException("Required original is unavailable");
    }
    default Optional<ShotRendition> shotRendition(String tenantId, String projectId, ArtifactId id, ContentDigest digest) {
        return Optional.empty();
    }
    default Optional<ArtifactSourceFacts> findForExecution(String tenantId, String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return find(tenantId, projectId, artifactId, digest);
    }
    /** Raster verification for bounded picture execution, including older immutable observations. */
    default Optional<ArtifactSourceFacts> findForPictureExecution(String tenantId, String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return findForExecution(tenantId, projectId, artifactId, digest);
    }
    /** Reinspect older pins when decoded evidence predates version two. */
    default Optional<ArtifactSourceFacts> findForRepresentation(String tenantId,String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return findForSpatialEditing(tenantId,projectId,artifactId,digest);
    }
    /** Verified source display basis for source-relative spatial editing. */
    default Optional<ArtifactSourceFacts> findForSpatialEditing(String tenantId, String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return findForPictureExecution(tenantId, projectId, artifactId, digest);
    }
    /** Picture coverage may require request-local verification of an older immutable observation. */
    default Optional<ArtifactSourceFacts> findForVideoPlayback(String tenantId, String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return findForExecution(tenantId, projectId, artifactId, digest);
    }
    /** Audio coverage may require request-local verification of an older immutable observation. */
    default Optional<ArtifactSourceFacts> findForAudioPlayback(String tenantId, String projectId,
            ArtifactId artifactId, ContentDigest digest) {
        return findForExecution(tenantId, projectId, artifactId, digest);
    }
}
