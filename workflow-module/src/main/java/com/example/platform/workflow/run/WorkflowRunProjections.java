package com.example.platform.workflow.run;

import com.example.platform.workflow.plan.WorkflowPlanCodec;
import com.example.platform.workflow.plan.WorkflowStepIdentity;
import io.temporal.failure.ApplicationFailure;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;

/** Persist accepted activity results and terminal outcomes under the run lock. */
public class WorkflowRunProjections {
    protected final WorkflowRunStore store;
    private final WorkflowPlanCodec codec = new WorkflowPlanCodec();
    public WorkflowRunProjections(WorkflowRunStore store) { this.store = store; }

    protected WorkflowRunStore.Run lockProjection(String runId, String stepId) {
        return store.lock(runId);
    }

    @Transactional
    public void stepCompleted(String runId, String stepId, String result) {
        var run = lockProjection(runId, stepId);
        if (WorkflowRunStore.terminal(run)) return;
        store.completed(runId, stepId, result);
    }

    @Transactional
    public String terminal(String runId, String status, String failureCode, String failedStep) {
        if (!Set.of("SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT").contains(status))
            throw ApplicationFailure.newNonRetryableFailure("Invalid terminal state", "WORKFLOW_INVALID_STATE");
        var run = lockProjection(runId, failedStep);
        if (WorkflowRunStore.terminal(run)) return run.status();
        String effective = run.cancelRequested() ? "CANCELLED" : status;
        if (run.cancelRequested()) failureCode = "CANCELLED";
        if ("SUCCEEDED".equals(effective)
                && !store.completed(
                        runId,
                        WorkflowStepIdentity.root(codec.decode(run.planJson()).rootNodeId())))
            throw ApplicationFailure.newNonRetryableFailure("Cannot complete an unfinished plan", "WORKFLOW_INVALID_STATE");
        if (!"SUCCEEDED".equals(effective))
            store.failedStep(runId, failedStep, effective, failureCode);
        store.terminal(runId, effective, "SUCCEEDED".equals(effective) ? null : failureCode);
        return effective;
    }

}
