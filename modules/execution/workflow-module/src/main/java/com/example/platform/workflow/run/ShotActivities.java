package com.example.platform.workflow.run;

import com.example.platform.workflow.plan.WorkflowPlanValidator;
import com.example.platform.workflow.plan.WorkflowPlan;
import com.example.platform.workflow.temporal.ShotResultActivities;
import io.temporal.activity.Activity;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import io.temporal.failure.ApplicationFailure;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Imported only by the workflow worker. Never scanned into the API. */
@Import(WorkflowRunStore.class)
public class ShotActivities {
    @Bean
    com.example.platform.workflow.run.CreativeResults creativeResults(WorkflowRunStore store) {
        return new com.example.platform.workflow.run.CreativeResults(store);
    }

    @Bean
    ShotResults shotResults(WorkflowRunStore store) { return new ShotResults(store); }

    @Bean
    ProcessResults processResults(WorkflowRunStore store) {
        return new ProcessResults(store);
    }

    /** Process workers may register waits and project results. They cannot invoke edits. */
    @ActivityInterface
    public interface ProcessActivities extends ShotResultActivities {
        @ActivityMethod void waiting(String runId, String stepId, String kind, long deadline);
    }

    public static class ProcessResults extends WorkflowRunProjections implements ProcessActivities {
        public ProcessResults(WorkflowRunStore store) { super(store); }

        @Override
        protected WorkflowRunStore.Run lockedRun(String runId) {
            if (!WorkflowDispatch.workflowId(runId).equals(Activity.getExecutionContext().getInfo().getWorkflowId())) {
                throw ApplicationFailure.newNonRetryableFailure("Wrong workflow identity", "WORKFLOW_INVALID_STATE");
            }
            var run = super.lockedRun(runId);
            var plan = codec.decode(run.planJson());
            if (!run.tenantId().equals(plan.tenantId()) || !run.projectId().equals(plan.projectId())
                    || !run.definitionId().equals(plan.definitionId()) || run.definitionVersion() != plan.definitionVersion()
                    || !run.workflowPlanDigest().equals(codec.digest(plan))
                    || WorkflowPlanValidator.requiresDedicatedQueue(plan) || containsOperation(plan)) {
                throw ApplicationFailure.newNonRetryableFailure("Not a pinned process plan", "WORKFLOW_INVALID_STATE");
            }
            return run;
        }

        // Leave historical effects and their receipts with the original owner.
        private static boolean containsOperation(WorkflowPlan plan) {
            for (var node : plan.nodes()) {
                if (node.operation() != null || node.kind() == WorkflowPlan.Kind.OPERATION_INVOCATION
                        || (node.childPlan() != null && containsOperation(node.childPlan().plan()))) return true;
            }
            return false;
        }
    }

    public static class ShotResults extends WorkflowRunProjections implements ShotResultActivities {
        public ShotResults(WorkflowRunStore store) { super(store); }
    }
}
