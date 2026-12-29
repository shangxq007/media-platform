package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.shared.identity.ArtifactId;
import java.util.List;
import java.util.Optional;

/** Owner-provided workspace access query for Composition and other platform consumers. */
public interface ArtifactWorkspaceAccessQuery {
    record Lineage(List<String> parents, List<String> children) {
        public Lineage {
            parents = List.copyOf(parents);
            children = List.copyOf(children);
        }
    }

    Lineage lineage(String tenantId, String workspaceId, ArtifactId artifactId);

    Optional<Artifact> findArtifact(String tenantId, String workspaceId, ArtifactId artifactId);
}
