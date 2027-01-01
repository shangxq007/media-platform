package com.example.platform.artifact.app;

import com.example.platform.shared.identity.ArtifactId;

public interface DocumentArtifacts {
    record DocumentDelivery(String artifactId, String digest, long byteLength) {}
    DocumentDelivery publish(ArtifactProjectScope project, String workspace, ArtifactId image,
                     String revisionDigest, String operationKey, byte[] html);
    byte[] download(ArtifactProjectScope project, DocumentDelivery delivery);
}
