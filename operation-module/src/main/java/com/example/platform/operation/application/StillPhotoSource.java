package com.example.platform.operation.application;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import java.util.Optional;

/** Read only the still-image facts of the exact Artifact and stream pin. */
final class StillPhotoSource {
    private StillPhotoSource() {}

    static Optional<CompositionAspectRatio> aspect(ArtifactSourceFactsQuery facts, String tenant, String project,
            ArtifactId artifact, ContentDigest digest, String streamId) {
        return facts.find(tenant, project, artifact, digest).stream().flatMap(source -> source.streams().stream())
                .filter(stream -> stream.stillImage() && stream.streamId().equals(streamId))
                .map(ArtifactSourceFacts.Stream::displayAspectRatio).map(CompositionAspectRatio::fromKey).findFirst();
    }
}
