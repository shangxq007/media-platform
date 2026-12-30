package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.shared.identity.ArtifactId;
import java.util.List;
import java.util.Optional;

/** Persistence-neutral scoped query port for application Artifact discovery. */
public interface ArtifactApplicationQuery {
    Optional<Artifact> findProjectArtifact(ArtifactProjectScope scope, ArtifactId artifactId);

    List<Artifact> findArtifacts(ArtifactScope scope, int limit);

    long countArtifacts(ArtifactScope scope);

    Optional<Artifact> findArtifact(ArtifactScope scope, ArtifactId artifactId);

    /** Hold this exact, still usable output until the referencing transaction ends. */
    boolean lockAvailableOutput(ArtifactOutputReference output);
}
