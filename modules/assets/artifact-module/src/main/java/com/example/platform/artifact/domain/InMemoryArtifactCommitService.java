package com.example.platform.artifact.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory implementation of {@link ArtifactCommitService} for testing and development.
 *
 * <p>Provides the same transactional semantics as a database-backed implementation:
 * atomic creation, idempotency, and conflict detection.
 */
public class InMemoryArtifactCommitService implements ArtifactCommitService {

    private record Key(String tenant, String token) {}
    private record Receipt(ArtifactCommitRequest intent, ArtifactCommitResult result) {}

    private final Map<String, String> owners = new HashMap<>();
    private final Map<Key, Receipt> receipts = new HashMap<>();

    @Override
    public synchronized ArtifactCommitResult commit(ArtifactCommitRequest request) {
        Objects.requireNonNull(request, "request");
        var declarations = ProvenanceValidator.validateDeclarations(request.artifactId(), request.provenanceDeclarations());
        if (!declarations.valid()) {
            var invalid = declarations.declarationErrorContext().declaration();
            throw invalidEdge(request, invalid, declarations);
        }

        var key = new Key(request.tenantId(), request.idempotencyKey());
        var previous = receipts.get(key);
        if (previous != null) {
            if (!ArtifactCommitIdentity.sameIntent(previous.intent(), request)) {
                throw new ArtifactErrorCode.ArtifactDomainException(
                        ArtifactErrorCode.Error.builder(ArtifactErrorCode.Code.ARTIFACT_IDEMPOTENCY_CONFLICT)
                                .tenantId(request.tenantId())
                                .artifactId(request.artifactId().value())
                                .expected(previous.result().artifact().contentDigest().canonicalValue())
                                .actual(request.contentDigest().canonicalValue())
                                .build()
                );
            }
            return previous.result();
        }

        // Check for artifact already exists
        if (owners.containsKey(request.artifactId().value())) {
            throw new ArtifactErrorCode.ArtifactDomainException(
                    ArtifactErrorCode.Error.builder(ArtifactErrorCode.Code.ARTIFACT_ALREADY_EXISTS)
                            .tenantId(request.tenantId())
                            .artifactId(request.artifactId().value())
                            .build()
            );
        }

        // Create artifact (starts as REGISTERING)
        Artifact artifact = new Artifact(
                request.artifactId(),
                request.tenantId(),
                request.contentDigest(),
                request.byteLength(),
                request.mediaType(),
                request.artifactKind(),
                ArtifactState.REGISTERING,
                request.schemaVersion(),
                request.createdAt()
        );

        // Create replica binding
        ArtifactReplicaBinding binding = new ArtifactReplicaBinding(
                "binding-" + request.artifactId().value(),
                request.artifactId(),
                request.storageObjectId(),
                request.storageReplicaId(),
                request.providerId(),
                request.replicaRole(),
                request.region(),
                request.createdAt()
        );

        // Transition to AVAILABLE (valid: REGISTERING -> AVAILABLE)
        if (!ArtifactStateMachine.canTransition(ArtifactState.REGISTERING, ArtifactState.AVAILABLE)) {
            throw new ArtifactErrorCode.ArtifactDomainException(
                    ArtifactErrorCode.Error.builder(ArtifactErrorCode.Code.ARTIFACT_STATE_INVALID)
                            .tenantId(request.tenantId())
                            .artifactId(request.artifactId().value())
                            .expected("REGISTERING -> AVAILABLE")
                            .actual("transition rejected by state machine")
                            .build()
            );
        }
        artifact = artifact.withState(ArtifactState.AVAILABLE);

        // As in the JDBC commit, all edges point from a new child to already committed parents.
        // Validate the entire request locally before making the child itself eligible as a parent.
        var endpoints = new HashMap<String, String>();
        endpoints.put(artifact.artifactId().value(), artifact.tenantId());
        List<ProvenanceEdge> edgeResults = new ArrayList<>();
        for (var decl : request.provenanceDeclarations()) {
            String parent = decl.parentArtifactId().value();
            if (request.tenantId().equals(owners.get(parent))) endpoints.put(parent, request.tenantId());
            ProvenanceEdge edge = new ProvenanceEdge(
                    ProvenanceValidator.canonicalEdgeId(request.artifactId(), decl.parentArtifactId()),
                    request.tenantId(),
                    decl.parentArtifactId(),
                    request.artifactId(),
                    decl.relationType(),
                    decl.operationId(),
                    decl.operationVersion(),
                    decl.attemptId(),
                    decl.requestDigest(),
                    decl.resultDigest(),
                    request.createdAt()
            );

            var validation = ProvenanceValidator.validateEdge(edge, edgeResults, endpoints);
            if (!validation.valid()) throw invalidEdge(request, decl, validation);
            edgeResults.add(edge);
        }

        var result = new ArtifactCommitResult(artifact, binding, edgeResults, request.idempotencyKey());
        owners.put(artifact.artifactId().value(), artifact.tenantId());
        receipts.put(key, new Receipt(request, result));
        return result;
    }

    private static ArtifactErrorCode.ProvenanceException invalidEdge(ArtifactCommitRequest request,
            ArtifactCommitRequest.ProvenanceEdgeDeclaration decl, ProvenanceValidator.ValidationResult validation) {
        var error = ArtifactErrorCode.Error.builder(validation.errorCode())
                .tenantId(request.tenantId())
                .artifactId(request.artifactId().value())
                .childArtifactId(request.artifactId().value())
                .parentArtifactId(decl.parentArtifactId().value())
                .operationId(decl.operationId())
                .attemptId(decl.attemptId())
                .build();
        return new ArtifactErrorCode.ProvenanceException(error, validation.violations());
    }

    @Override
    public synchronized Optional<ArtifactCommitResult> findByIdempotencyKey(String tenantId, String idempotencyKey) {
        return Optional.ofNullable(receipts.get(new Key(tenantId, idempotencyKey))).map(Receipt::result);
    }
}
