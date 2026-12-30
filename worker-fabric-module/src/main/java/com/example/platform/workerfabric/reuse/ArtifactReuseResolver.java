package com.example.platform.workerfabric.reuse;

import com.example.platform.execution.taskgraph.Cacheability;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.execution.taskgraph.ExecutionReuseKey;
import java.util.Objects;

/** Runtime reuse lookup followed by mandatory Artifact authority validation. */
public final class ArtifactReuseResolver {

    private final ArtifactReuseIndexPort index;
    private final ArtifactQueryService artifacts;
    private final com.example.platform.artifact.app.ArtifactApplicationQuery scopedArtifacts;

    public ArtifactReuseResolver(ArtifactReuseIndexPort index, ArtifactQueryService artifacts) {
        this(index, artifacts, null);
    }
    public ArtifactReuseResolver(ArtifactReuseIndexPort index, ArtifactQueryService artifacts,
            com.example.platform.artifact.app.ArtifactApplicationQuery scopedArtifacts) {
        this.scopedArtifacts = scopedArtifacts;
        this.index = Objects.requireNonNull(index, "index");
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    }

    public ValidatedReuseDecision resolve(
            String tenantId,
            ExecutionReuseKey executionReuseKey,
            Cacheability cacheability) {
        return resolve(tenantId, executionReuseKey, cacheability, true);
    }

    private ValidatedReuseDecision resolve(
            String tenantId, ExecutionReuseKey executionReuseKey, Cacheability cacheability,
            boolean removeInvalidWinner) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(executionReuseKey, "executionReuseKey");
        Objects.requireNonNull(cacheability, "cacheability");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (cacheability != Cacheability.CACHEABLE) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.NOT_CACHEABLE,
                    "execution is not proven fully pinned and deterministically cacheable");
        }
        ReusableArtifactRecord record;
        try {
            record = index.lookup(tenantId, executionReuseKey).orElse(null);
        } catch (RuntimeException lookupFailure) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.MISS,
                    "reuse index lookup failed closed");
        }
        if (record == null) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.MISS, "reuse index miss");
        }
        if (!tenantId.equals(record.tenantId())) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.UNAUTHORIZED,
                    "reuse index record tenant does not match request tenant");
        }
        if (!executionReuseKey.equals(record.executionReuseKey())) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.MISS, "reuse index returned a different key");
        }
        var decision = validate(tenantId, record);
        if (removeInvalidWinner && (decision.outcome() == ValidatedReuseDecision.Outcome.STALE
                || decision.outcome() == ValidatedReuseDecision.Outcome.CORRUPT)) {
            try {
                index.evict(record);
            } catch (RuntimeException unavailable) {
                // Failure to remove a hint cannot turn the rejected result into a hit.
            }
        }
        return decision;
    }

    private ValidatedReuseDecision validate(String tenantId, ReusableArtifactRecord record) {
        Artifact artifact;
        try {
            artifact = artifacts.getArtifact(tenantId, record.artifactPin().artifactId())
                    .orElse(null);
        } catch (RuntimeException authorityFailure) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.MISS,
                    "Artifact authority validation unavailable");
        }
        if (artifact == null) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.STALE,
                    "Artifact authority has no tenant-authorized Artifact");
        }
        if (!tenantId.equals(artifact.tenantId()) || !record.artifactPin().artifactId().equals(artifact.artifactId())) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.UNAUTHORIZED, "Artifact authority returned a different identity");
        }
        if (!artifact.contentDigest().matches(record.artifactPin().contentDigest())) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.CORRUPT,
                    "Artifact authority ContentDigest does not match reuse index pin");
        }
        if (artifact.state() == ArtifactState.QUARANTINED
                || artifact.state() == ArtifactState.FAILED) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.CORRUPT,
                    "Artifact is quarantined or failed");
        }
        if (artifact.state() != ArtifactState.AVAILABLE) {
            return ValidatedReuseDecision.reject(
                    ValidatedReuseDecision.Outcome.STALE,
                    "Artifact is not AVAILABLE");
        }
        return ValidatedReuseDecision.hit(record);
    }

    /** Validates an intermediate as an authorized input, never as the current execution's output. */
    public ValidatedReuseDecision resolveIntermediate(String tenantId, String projectId,
            ExecutionReuseKey key, Cacheability cacheability,
            com.example.platform.execution.taskgraph.ExecutableTaskId expectedTask) {
        var decision = resolve(tenantId, key, cacheability, false);
        if (decision.outcome() != ValidatedReuseDecision.Outcome.VALIDATED_HIT) return decision;
        var record = decision.record().orElseThrow();
        if (scopedArtifacts == null || projectId == null || !expectedTask.equals(record.executableTaskId()))
            return ValidatedReuseDecision.reject(ValidatedReuseDecision.Outcome.UNAUTHORIZED, "intermediate input scope or computation proof absent");
        try {
            var id = record.artifactPin().artifactId();
            var artifact = scopedArtifacts.findProjectArtifact(
                    new com.example.platform.artifact.app.ArtifactProjectScope(tenantId, projectId), id).orElse(null);
            if (artifact == null || !tenantId.equals(artifact.tenantId()) || !id.equals(artifact.artifactId())
                    || artifact.state() != ArtifactState.AVAILABLE
                    || artifact.artifactKind() != com.example.platform.artifact.domain.ArtifactKind.DERIVED_MEDIA
                    || !artifact.contentDigest().matches(record.artifactPin().contentDigest()))
                return ValidatedReuseDecision.reject(ValidatedReuseDecision.Outcome.UNAUTHORIZED, "no committed derived input in execution project");
            return decision;
        } catch (RuntimeException unavailable) {
            return ValidatedReuseDecision.reject(ValidatedReuseDecision.Outcome.MISS, "intermediate input authority unavailable; execute normally");
        }
    }
}
