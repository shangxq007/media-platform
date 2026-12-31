package com.example.platform.workflow.run;

import com.example.platform.workflow.plan.*;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import io.temporal.failure.ApplicationFailure;
import org.springframework.transaction.annotation.Transactional;
import com.example.platform.workflow.temporal.ShotResultActivities;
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
    ProcessResults processResults(WorkflowRunStore store) { return new ProcessResults(store); }

    /** Projection-only binding. The standalone worker has no Operation invocation authority. */
    @ActivityInterface
    public interface ProcessActivities extends ShotResultActivities {
        @ActivityMethod void waiting(String runId, String stepId, String kind, long deadline);
    }

    public static class ProcessResults extends WorkflowRunProjections implements ProcessActivities {
        private final WorkflowPlanCodec codec = new WorkflowPlanCodec();

        public ProcessResults(WorkflowRunStore store) { super(store); }

        @Override
        @Transactional
        public void waiting(String runId, String stepId, String kind, long deadline) {
            var run = store.lock(runId);
            var plan = codec.decode(run.planJson());
            if (WorkflowRunStore.terminal(run) || run.cancelRequested()
                    || ShotProductionPlan.DEFINITION.equals(run.definitionId()) || CreativePlan.matches(plan)
                    || !run.workflowPlanDigest().equals(codec.digest(plan))
                    || !matchesWait(plan, stepId, kind, true))
                throw ApplicationFailure.newNonRetryableFailure("Invalid process wait", "WORKFLOW_INVALID_STATE");
            store.waiting(runId, stepId, kind, deadline);
            store.running(runId);
        }

        private boolean matchesWait(WorkflowPlan plan, String step, String kind, boolean topLevel) {
            for (var node : plan.nodes()) {
                if (node.childPlan() != null && matchesWait(node.childPlan().plan(), step, kind, false)) return true;
                if (node.kind() == WorkflowPlan.Kind.WAIT && node.waitSpec().kind().name().equals(kind)
                        && step.startsWith(node.id() + ":") && step.substring(node.id().length() + 1).matches("[0-9a-f]{64}")
                        && (!topLevel || !node.id().equals(plan.rootNodeId()) || WorkflowStepIdentity.root(node.id()).equals(step)))
                    return true;
            }
            return false;
        }
    }

    public static class ShotResults extends WorkflowRunProjections implements ShotResultActivities {
        public ShotResults(WorkflowRunStore store) { super(store); }
    }
}
