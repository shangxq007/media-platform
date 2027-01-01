package com.example.platform.workerfabric.reuse;

import com.example.platform.workerfabric.domain.BackendExecutionHandle;
import com.example.platform.workerfabric.domain.CompletionEventId;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import java.util.Objects;

/** A grant binds one task and one backend attempt. It carries no observed execution result. */
public record TaskRuntimeExecution(
        RuntimeExecutionContext runtimeContext,
        CompletionEventId completionEventId,
        BackendExecutionHandle backendExecutionHandle,
        DurableOutputTarget durableOutputTarget,
        ArtifactCommitMetadata artifactCommitMetadata,
        java.util.List<com.example.platform.artifact.domain.ArtifactDerivation> derivations) {

    public TaskRuntimeExecution(RuntimeExecutionContext runtimeContext, CompletionEventId completionEventId,
            BackendExecutionHandle backendExecutionHandle,
            DurableOutputTarget durableOutputTarget,ArtifactCommitMetadata artifactCommitMetadata) {
        this(runtimeContext, completionEventId, backendExecutionHandle, durableOutputTarget, artifactCommitMetadata, java.util.List.of());
    }
    public TaskRuntimeExecution {
        derivations=java.util.List.copyOf(Objects.requireNonNull(derivations,"derivations"));
        Objects.requireNonNull(runtimeContext, "runtimeContext");
        Objects.requireNonNull(completionEventId, "completionEventId");
        Objects.requireNonNull(backendExecutionHandle, "backendExecutionHandle");
        Objects.requireNonNull(durableOutputTarget, "durableOutputTarget");
        Objects.requireNonNull(artifactCommitMetadata, "artifactCommitMetadata");
        if (!backendExecutionHandle.executionAttemptId().equals(runtimeContext.platformExecutionAttemptId())
                || !backendExecutionHandle.ownershipGeneration().equals(runtimeContext.platformOwnershipGeneration())) {
            throw new IllegalArgumentException(
                    "backend handle must match runtime attempt and generation");
        }
    }
}
