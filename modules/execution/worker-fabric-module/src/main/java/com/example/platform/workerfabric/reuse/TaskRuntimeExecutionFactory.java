package com.example.platform.workerfabric.reuse;

import com.example.platform.execution.taskgraph.ExecutableTask;
import com.example.platform.workerfabric.domain.AssignmentGrant;
import com.example.platform.workerfabric.domain.CompletionEventId;
import com.example.platform.workerfabric.domain.ExecutionAttempt;
import com.example.platform.workerfabric.domain.NativeWorkerBackendExecutionHandle;
import com.example.platform.workerfabric.domain.TaskLease;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import java.util.Objects;

/**
 * P2-5b-2a-2b: builds the {@link TaskRuntimeExecution} for one already-granted task.
 *
 * <p>The runtime context and the completion handle are derived from the durable Task D grant — the
 * attempt, its ownership generation and its lease — never from caller-supplied identities, so an
 * execution cannot be constructed for a task the platform did not actually grant. The remaining two
 * fields are the caller's publication intent: the storage target and the artifact metadata are
 * supplied by the composition root, because no provider/worker/graph value carries the tenant,
 * storage or artifact identity of an output.
 *
 * <p><b>Fail closed.</b> A grant whose attempt or lease does not bind the exact task raises
 * {@link TaskRuntimeExecutionConstructionException}; nothing is repaired or defaulted.
 *
 * <p>The deterministic event ID correlates retries. Only the closed loop can report success,
 * after output staging and the validated durable commit.
 */
public final class TaskRuntimeExecutionFactory {

    private TaskRuntimeExecutionFactory() {
    }

    /**
     * Builds the runtime execution for {@code task} from its current grant and the caller's
     * publication intent.
     *
     * @throws TaskRuntimeExecutionConstructionException when the grant does not bind this exact task
     */
    public static TaskRuntimeExecution build(
            ExecutableTask task,
            AssignmentGrant grant,
            DurableOutputTarget durableOutputTarget,
            ArtifactCommitMetadata artifactCommitMetadata) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(grant, "grant");
        Objects.requireNonNull(durableOutputTarget, "durableOutputTarget");
        Objects.requireNonNull(artifactCommitMetadata, "artifactCommitMetadata");

        ExecutionAttempt attempt = grant.attempt();
        TaskLease lease = grant.lease();
        if (!attempt.executableTaskId().equals(task.id())) {
            throw new TaskRuntimeExecutionConstructionException(
                    "GRANT_ATTEMPT_TASK_MISMATCH",
                    "granted attempt does not bind the exact executable task");
        }
        if (!lease.executableTaskId().equals(task.id())
                || !lease.executionAttemptId().equals(attempt.id())
                || !lease.ownershipGeneration().equals(attempt.ownershipGeneration())) {
            throw new TaskRuntimeExecutionConstructionException(
                    "GRANT_LEASE_TASK_MISMATCH",
                    "granted lease does not bind the exact task, attempt and generation");
        }

        RuntimeExecutionContext runtimeContext = new RuntimeExecutionContext(
                task.id(),
                task.providerBindingPin(),
                attempt.id(),
                attempt.ownershipGeneration());
        CompletionEventId completionEventId = new CompletionEventId(
                "native-completion-" + attempt.id().value() + "-"
                        + attempt.ownershipGeneration().value());
        return new TaskRuntimeExecution(
                runtimeContext, completionEventId,
                NativeWorkerBackendExecutionHandle.forLease(
                        attempt.id(), attempt.ownershipGeneration(), lease.id()),
                durableOutputTarget, artifactCommitMetadata);
    }
}
