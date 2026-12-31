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

        private static ApplicationFailure invalid() {
            return ApplicationFailure.newNonRetryableFailure("Invalid process projection", "WORKFLOW_INVALID_STATE");
        }

        @Override
        protected WorkflowRunStore.Run lockProjection(String runId, String stepId) {
            return checked(runId, stepId, null);
        }

        private WorkflowRunStore.Run checked(String runId, String step, String waitKind) {
            var info = io.temporal.activity.Activity.getExecutionContext().getInfo();
            if (!WorkflowDispatch.workflowId(runId).equals(info.getWorkflowId())
                    || !"workflow-process".equals(info.getActivityTaskQueue())) throw invalid();
            var run = store.lock(runId);
            var plan = codec.decode(run.planJson());
            if (!run.workflowPlanDigest().equals(codec.digest(plan))
                    || !run.tenantId().equals(plan.tenantId()) || !run.projectId().equals(plan.projectId())
                    || !run.definitionId().equals(plan.definitionId()) || run.definitionVersion() != plan.definitionVersion()
                    || ShotProductionPlan.DEFINITION.equals(run.definitionId()) || CreativePlan.matches(plan))
                throw invalid();
            if (step != null && !matches(runId, plan, plan.rootNodeId(),
                    WorkflowStepIdentity.root(plan.rootNodeId()), step, waitKind)) throw invalid();
            return run;
        }

        @Override
        @Transactional
        public void waiting(String runId, String stepId, String kind, long deadline) {
            if (stepId == null || kind == null) throw invalid();
            var run = checked(runId, stepId, kind);
            if (WorkflowRunStore.terminal(run) || run.cancelRequested()) throw invalid();
            store.waiting(runId, stepId, kind, deadline);
            store.running(runId);
        }

        @Override
        @Transactional
        public void stepCompleted(String runId, String stepId, String result) {
            if (stepId == null) throw invalid();
            super.stepCompleted(runId, stepId, result);
        }

        private boolean matches(String runId, WorkflowPlan plan, String id, String position,
                                String step, String waitKind) {
            var node = plan.nodes().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
            if (position.equals(step))
                return waitKind == null || node.waitSpec() != null && node.waitSpec().kind().name().equals(waitKind);
            if (node.childPlan() != null) {
                var sub = node.childPlan().plan();
                String root = sub.rootNodeId();
                return matches(runId, sub, root, WorkflowStepIdentity.child(position + "/child", root), step, waitKind);
            }
            for (var edge : plan.edges()) {
                if (!edge.parentId().equals(id)) continue;
                String child = edge.childId();
                if (node.bound() == 0) {
                    if (matches(runId, plan, child, WorkflowStepIdentity.child(position, child), step, waitKind))
                        return true;
                    continue;
                }
                // Only descend into the current batch. Never expand the product of nested loop bounds.
                int width = Math.max(1, node.concurrency());
                String prefix = position + (node.kind() == WorkflowPlan.Kind.LOOP ? "/iteration-" : "/item-");
                boolean open = false;
                for (int i = 0; i < node.bound(); i++) {
                    if (open && i % width == 0) break;
                    String path = WorkflowStepIdentity.child(prefix + i, child);
                    if (store.completed(runId, path)) {
                        if (path.equals(step) && waitKind == null) return true;
                        continue;
                    }
                    open = true;
                    if (matches(runId, plan, child, path, step, waitKind)) return true;
                }
            }
            return false;
        }
    }

    public static class ShotResults extends WorkflowRunProjections implements ShotResultActivities {
        public ShotResults(WorkflowRunStore store) { super(store); }
    }
}
