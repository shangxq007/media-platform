package com.example.platform.artifact.infrastructure;

import com.example.platform.artifact.app.*;
import com.example.platform.artifact.domain.*;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.web.TenantGuard;
import com.example.platform.storage.api.*;
import java.util.List;
import java.util.HexFormat;
import org.springframework.stereotype.Service;

@Service
public class DocumentArtifactService implements DocumentArtifacts {
    private final DocumentStorage storage;
    private final ArtifactCommitService commits;
    private final StoragePlacementQuery placements;
    private final ArtifactApplicationQuery scoped;
    private final ArtifactQueryService artifacts;

    public DocumentArtifactService(DocumentStorage storage, ArtifactCommitService commits,
            StoragePlacementQuery placements, ArtifactApplicationQuery scoped, ArtifactQueryService artifacts) {
        this.storage = storage;
        this.commits = commits;
        this.placements = placements;
        this.scoped = scoped;
        this.artifacts = artifacts;
    }

    @Override
    public DocumentDelivery publish(ArtifactProjectScope project, String workspace, ArtifactId image,
                            String revisionDigest, String operationKey, byte[] html) {
        TenantGuard.assertSameTenant(project.tenantId());
        var owner = new StorageOwnershipScope(project.tenantId(), project.projectId());
        var issued = storage.writeHtml(owner, new IssuanceIdempotencyKey(operationKey), html).issuance();
        var location = issued.placement();
        var digest = location.committedDigest();
        if (location.committedLength() != html.length || !hash(html).equals(digest.canonicalValue()))
            throw new IllegalStateException("HTML issuance changed");
        var at = issued.receipt().issuedAt();
        var edge = new ArtifactCommitRequest.ProvenanceEdgeDeclaration(image, ProvenanceRelationType.COMPOSED_FROM,
                "article.html", 1, operationKey, revisionDigest, digest.canonicalValue());
        var accepted = commits.commit(new ArtifactCommitRequest(new ArtifactId(operationKey), owner.tenantId(),
                digest, html.length, ArtifactMediaType.TEXT, ArtifactKind.DELIVERY_RENDITION,
                Artifact.CURRENT_SCHEMA_VERSION, issued.objectId(), location.replicaId(), location.location().providerId(),
                ReplicaRole.PRIMARY, location.location().region(), operationKey, List.of(edge), at, at,
                null, owner.projectId(), workspace)).artifact();
        if (!accepted.contentDigest().matches(digest) || !operationKey.equals(accepted.artifactId().value()))
            throw new IllegalStateException("Conflicting document receipt");
        return new DocumentDelivery(accepted.artifactId().value(), digest.canonicalValue(), html.length);
    }

    @Override
    public byte[] download(ArtifactProjectScope project, DocumentDelivery delivery) {
        TenantGuard.assertSameTenant(project.tenantId());
        var id = new ArtifactId(delivery.artifactId());
        var artifact = scoped.findProjectArtifact(project, id).orElseThrow();
        if (artifact.state() != ArtifactState.AVAILABLE || artifact.artifactKind() != ArtifactKind.DELIVERY_RENDITION
                || artifact.mediaType() != ArtifactMediaType.TEXT || artifact.byteLength() != delivery.byteLength()
                || !delivery.digest().equals(artifact.contentDigest().canonicalValue()))
            throw new IllegalStateException("Document unavailable");
        var owner = new StorageOwnershipScope(project.tenantId(), project.projectId());
        for (var replica : artifacts.listReplicas(project.tenantId(), id)) {
            var bytes = placements.read(owner, replica.storageObjectId(), replica.storageReplicaId());
            if (bytes.length == delivery.byteLength() && hash(bytes).equals(delivery.digest())) return bytes;
        }
        throw new IllegalStateException("Document content unavailable");
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
