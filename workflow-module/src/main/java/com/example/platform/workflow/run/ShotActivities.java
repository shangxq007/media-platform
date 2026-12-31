package com.example.platform.workflow.run;

import com.example.platform.workflow.plan.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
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
            if (step != null) {
                var path = new ProjectionPath(run, step, waitKind);
                if (!path.select(plan, plan.rootNodeId())
                        || !path.matches(plan, plan.rootNodeId(), WorkflowStepIdentity.root(plan.rootNodeId()), null))
                    throw invalid();
            }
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

        // A projection checks only the pinned branches containing its node. Load completed
        // identities once, and only when resolving an indexed path, never per possible item.
        private final class ProjectionPath {
            private final WorkflowRunStore.Run run;
            private final String step;
            private final String waitKind;
            private final Set<WorkflowPlan.Node> path =
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            private Set<String> completed;
            private java.util.Map<String, String> inputs;

            @SuppressWarnings("unchecked")
            private java.util.Map<String, String> inputs() {
                if (inputs == null) inputs = RunJson.read(run.inputsJson(), java.util.Map.class);
                return inputs;
            }

            ProjectionPath(WorkflowRunStore.Run run, String step, String waitKind) {
                this.run = run;
                this.step = step;
                this.waitKind = waitKind;
            }

            private WorkflowPlan.Node node(WorkflowPlan plan, String id) {
                return plan.nodes().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
            }

            boolean select(WorkflowPlan plan, String id) {
                var current = node(plan, id);
                boolean found = step.startsWith(id + ":");
                if (current.childPlan() != null) {
                    var sub = current.childPlan().plan();
                    found |= select(sub, sub.rootNodeId());
                }
                for (var edge : plan.edges())
                    if (edge.parentId().equals(id)) found |= select(plan, edge.childId());
                if (found) path.add(current);
                return found;
            }

            boolean matches(WorkflowPlan plan, String id, String position, JsonNode item) {
                var current = node(plan, id);
                if (position.equals(step))
                    return waitKind == null || current.waitSpec() != null && current.waitSpec().kind().name().equals(waitKind);
                if (current.childPlan() != null) {
                    var sub = current.childPlan().plan();
                    String root = sub.rootNodeId();
                    return matches(sub, root, WorkflowStepIdentity.child(position + "/child", root), item);
                }
                for (var edge : plan.edges()) {
                    if (!edge.parentId().equals(id) || !path.contains(node(plan, edge.childId()))) continue;
                    String child = edge.childId();
                    if (current.bound() == 0) {
                        if (matches(plan, child, WorkflowStepIdentity.child(position, child), item)) return true;
                        continue;
                    }
                    if (completed == null) completed = store.completedStepIds(run.id());
                    if (completed.contains(position)) return false;
                    int width = Math.max(1, current.concurrency());
                    String prefix = position + (current.kind() == WorkflowPlan.Kind.LOOP ? "/iteration-" : "/item-");
                    boolean open = false;
                    int bound = current.bound();
                    JsonNode items = null;
                    if (current.collection() != null) {
                        items = RunJson.staticValue(current.collection(), inputs(), item);
                        if (items == null || !items.isArray() || items.size() > bound) return false;
                        bound = items.size();
                    }
                    for (int i = 0; i < bound; i++) {
                        if (open && i % width == 0) break;
                        String next = WorkflowStepIdentity.child(prefix + i, child);
                        if (completed.contains(next)) {
                            if (next.equals(step) && waitKind == null) return true;
                            continue;
                        }
                        open = true;
                        if (matches(plan, child, next, items == null ? item : items.get(i))) return true;
                    }
                }
                return false;
            }
        }
    }

    public static class ShotResults extends WorkflowRunProjections implements ShotResultActivities {
        public ShotResults(WorkflowRunStore store) { super(store); }
    }
}
