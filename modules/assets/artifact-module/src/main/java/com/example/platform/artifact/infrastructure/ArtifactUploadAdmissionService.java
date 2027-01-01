package com.example.platform.artifact.infrastructure;

import com.example.platform.artifact.contract.ArtifactContractFingerprint;
import com.example.platform.artifact.contract.ArtifactUploadAdmission;
import com.example.platform.artifact.contract.ArtifactUploadAdmissionPort;
import com.example.platform.artifact.contract.ArtifactSourceProbePort;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactCommitRequest;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactOutputFormat;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.web.TenantGuard;
import com.example.platform.storage.api.IssuanceIdempotencyKey;
import com.example.platform.storage.api.StorageOwnershipScope;
import com.example.platform.storage.api.StorageObjectIssuance.IssuanceResult;
import com.example.platform.storage.api.StorageObjectIssuance.ReceiptPurpose;
import java.util.Optional;
import com.example.platform.storage.api.StoragePlacementQuery;
import com.example.platform.storage.contract.namespace.NamespaceClass;
import com.example.platform.storage.contract.replica.ReplicaState;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.nio.file.Files;
import java.io.IOException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.ObjectProvider;

/** Source-media admission through the existing Storage receipt and Artifact commit authorities. */
@Service
public class ArtifactUploadAdmissionService implements ArtifactUploadAdmissionPort {
    private record PreparedSourceProof(ArtifactUploadAdmissionService owner,
            ArtifactUploadAdmission admission, ArtifactId artifactId, ArtifactSourceFacts facts)
            implements PreparedSource {}
    private final StoragePlacementQuery storage;
    private final ArtifactCommitService commits;
    private final ObjectProvider<ArtifactSourceProbePort> probe;
    private final ArtifactSourceFactsStore facts;
    private final TransactionTemplate transaction;

    public ArtifactUploadAdmissionService(StoragePlacementQuery storage, ArtifactCommitService commits,
            ObjectProvider<ArtifactSourceProbePort> probe, ArtifactSourceFactsStore facts,
            PlatformTransactionManager transactionManager) {
        this.storage = storage;
        this.commits = commits;
        this.probe = probe;
        this.facts = facts;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    private static ArtifactId sourceId(StorageOwnershipScope owner, ArtifactUploadAdmission admission) {
        return new ArtifactId("art-" + UUID.nameUUIDFromBytes((
                owner.tenantId() + "\0" + owner.projectId() + "\0" + admission.idempotencyKey())
                .getBytes(StandardCharsets.UTF_8)));
    }

    private Optional<IssuanceResult> currentSource(StorageOwnershipScope owner, ArtifactUploadAdmission admission) {
        var ref = admission.storage();
        return storage.findPlacement(owner, ref.objectId(), ref.replicaId()).filter(issued -> {
            var placement = issued.placement();
            var namespace = placement.location().namespace();
            return owner.equals(issued.owner())
                    && issued.receipt().purpose() == ReceiptPurpose.ORIGINAL_ISSUANCE
                    && ref.receiptKey().equals(issued.receipt().idempotencyKey().value())
                    && ref.issuanceId().equals(issued.receipt().receiptId())
                    && ref.objectId().equals(issued.objectId())
                    && ref.replicaId().equals(placement.replicaId())
                    && ref.providerId().equals(placement.location().providerId())
                    && namespace.namespaceClass() == NamespaceClass.SOURCE
                    && owner.tenantId().equals(namespace.tenantId())
                    && owner.projectId().equals(namespace.projectId())
                    && placement.state() == ReplicaState.AVAILABLE
                    && placement.committedDigest().equals(admission.digest())
                    && placement.committedLength() == admission.sizeBytes();
        });
    }

    @Override
    public PreparedSource prepare(ArtifactUploadAdmission admission) {
        TenantGuard.assertSameTenant(admission.scope().tenantId());
        if (admission.technicalMetadata().kind() != ArtifactKind.SOURCE_MEDIA
                || admission.lifecycle().state() != ArtifactState.AVAILABLE
                || !admission.lineage().parents().isEmpty()) {
            throw new IllegalArgumentException("source upload requires available, parentless source media");
        }
        var owner = new StorageOwnershipScope(
                admission.scope().tenantId(), admission.scope().projectId());
        currentSource(owner, admission).orElseThrow(() ->
                new IllegalArgumentException("source storage receipt unavailable or changed"));
        Object mime = admission.technicalMetadata().fields().get("mimeType");
        if (!(mime instanceof String mimeType)) {
            throw new IllegalArgumentException("source MIME type required");
        }
        var format = ArtifactOutputFormat.require(mimeType);
        if (format.mediaType() != admission.technicalMetadata().mediaType()) {
            throw new IllegalArgumentException("source media type does not match MIME");
        }
        var id = sourceId(owner, admission);
        var receiptKey = new IssuanceIdempotencyKey(admission.storage().receiptKey());
        ArtifactSourceFacts structure = storage.withVerifiedSource(owner, receiptKey, source -> {
            try (var input = Files.newInputStream(source)) {
                format.validate(input, Files.size(source));
            } catch (IOException unavailable) {
                throw new IllegalStateException("verified source signature unavailable", unavailable);
            }
            return probe.getObject().probe(id, source, mimeType);
        });
        ArtifactSourceFacts.Kind expectedKind = switch (format.mediaType()) {
            case VIDEO -> ArtifactSourceFacts.Kind.VIDEO;
            case AUDIO -> ArtifactSourceFacts.Kind.AUDIO;
            case IMAGE -> {
                if (format != ArtifactOutputFormat.JPEG || structure.streams().size() != 1
                        || !structure.streams().getFirst().stillImage()) {
                    throw new IllegalArgumentException("unsupported source image");
                }
                yield ArtifactSourceFacts.Kind.VIDEO;
            }
            default -> throw new IllegalArgumentException("unsupported source media");
        };
        if (structure.streams().stream().noneMatch(stream -> stream.kind() == expectedKind
                && stream.stillImage() == (format == ArtifactOutputFormat.JPEG))) {
            throw new IllegalArgumentException("source has no matching timed stream");
        }
        return new PreparedSourceProof(this, admission, id, structure);
    }

    @Override
    public AdmissionResult admitPrepared(PreparedSource prepared, ArtifactUploadAdmission admission) {
        if (!(prepared instanceof PreparedSourceProof proof) || proof.owner() != this)
            throw new IllegalArgumentException("source preparation proof unavailable");
        var original = proof.admission();
        if (original.contractVersion() != admission.contractVersion()
                || !original.scope().equals(admission.scope())
                || !original.storage().equals(admission.storage())
                || !original.digest().equals(admission.digest())
                || original.sizeBytes() != admission.sizeBytes()
                || !original.technicalMetadata().equals(admission.technicalMetadata())
                || !original.audit().equals(admission.audit())
                || !original.lifecycle().equals(admission.lifecycle())
                || !original.lineage().equals(admission.lineage())
                || !original.idempotencyKey().equals(admission.idempotencyKey())) {
            throw new IllegalArgumentException("prepared source differs from final admission");
        }
        TenantGuard.assertSameTenant(admission.scope().tenantId());
        var owner = new StorageOwnershipScope(admission.scope().tenantId(), admission.scope().projectId());
        var id = sourceId(owner, admission);
        if (!id.equals(proof.artifactId())) throw new IllegalArgumentException("prepared Artifact identity differs");
        var structure = proof.facts();
        var format = ArtifactOutputFormat.require((String) admission.technicalMetadata().fields().get("mimeType"));
        return transaction.execute(status -> {
            var current = currentSource(owner, admission)
                    .orElseThrow(() -> new IllegalStateException("source receipt changed before commit"));
            var placement = current.placement();
            var accepted = commits.commit(new ArtifactCommitRequest(
                    id, owner.tenantId(), admission.digest(), admission.sizeBytes(),
                    format.mediaType(), ArtifactKind.SOURCE_MEDIA, Artifact.CURRENT_SCHEMA_VERSION,
                    current.objectId(), placement.replicaId(), placement.location().providerId(),
                    ReplicaRole.PRIMARY, placement.location().region(),
                    "source-upload:" + admission.idempotencyKey(), List.of(),
                    current.receipt().issuedAt(), current.receipt().issuedAt(),
                    null, owner.projectId(), admission.scope().workspaceId()));
            if (!id.equals(accepted.artifact().artifactId())) {
                throw new IllegalStateException("source Artifact identity differs from accepted commit");
            }
            facts.record(admission.scope(), id, admission.digest(), structure);
            return new AdmissionResult(id, ArtifactContractFingerprint.upload(admission));
        });
    }
}
