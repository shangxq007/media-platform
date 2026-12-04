package com.example.platform.artifact.app;

import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.Optional;

/** Technical proof attached to immutable derivative bytes. A playback artifact is never admitted as a source. */
public interface ArtifactRepresentationEvidence {
    record Proof(String profile,String originalArtifact,String originalDigest,String streamId,String outputDigest,
                 String sourceTimeBase,String sourceFirstPts,String outputTimeBase,String outputFirstPts,
                 int frames,int width,int height,String intervalMapping) {}
    void recordProof(ArtifactProjectScope scope,ArtifactId output,ContentDigest digest,Proof proof);
    Optional<Proof> proof(ArtifactProjectScope scope,ArtifactId output,ContentDigest digest);
}
