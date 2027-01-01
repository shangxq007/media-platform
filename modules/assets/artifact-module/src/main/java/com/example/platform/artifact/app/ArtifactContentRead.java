package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactOutputFormat;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.digest.ContentDigest;

/** Authorized callers supply logical scope/identity only. No physical coordinates leave Artifact. */
public interface ArtifactContentRead {
    long MAX_CONTENT_BYTES = 64L * 1024 * 1024;

    /** The access descriptor and the byte reader must agree before probing any replica. */
    static void requireReadable(Artifact artifact) {
        if (artifact.state() == ArtifactState.AVAILABLE && artifact.byteLength() > 0
                && artifact.byteLength() <= MAX_CONTENT_BYTES) {
            for (var format : ArtifactOutputFormat.values()) {
                if (format.mediaType() == artifact.mediaType()) return;
            }
        }
        throw new ArtifactApplicationService.ArtifactAccessException(
                ArtifactApplicationService.ArtifactAccessFailure.NOT_AVAILABLE, "Artifact content unavailable");
    }

    record Content(byte[] bytes,String contentType,String fileName,ContentDigest digest) {
        public Content { bytes=bytes.clone(); }
        @Override public byte[] bytes(){return bytes.clone();}
    }
    Content readProjectArtifact(ArtifactProjectScope scope, ArtifactId artifactId);
    Content readProjectSourceArtifact(ArtifactProjectScope scope, ArtifactId artifactId);
    Content read(ArtifactScope scope,ArtifactId artifactId);
}
