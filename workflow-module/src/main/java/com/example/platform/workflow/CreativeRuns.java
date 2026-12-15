package com.example.platform.workflow;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The creative application's existing admission, acknowledgement and control operations. */
public interface CreativeRuns {
    record Start(
            String definitionId,
            int definitionVersion,
            String projectId,
            String idempotencyKey,
            String inputsJson) {
        public Start {
            if (definitionId == null
                    || definitionId.isBlank()
                    || definitionVersion < 1
                    || projectId == null
                    || projectId.isBlank()
                    || inputsJson == null)
                throw new IllegalArgumentException("Exact definition, Project and inputs required");
        }
    }

    record View(
            String id,
            String tenantId,
            String workspaceId,
            String projectId,
            String status,
            String workflowPlanDigest,
            String failureCode,
            List<Map<String, Object>> steps) {}

    /**
     * The application revalidates local creative inputs in this transaction, after the
     * workflow has distinguished a new approval from a historical receipt.
     */
    @FunctionalInterface
    interface CreativeReview {
        void check(boolean firstApproval);
    }

    record Decision(String releaseId, boolean approved, String actorId) {}

    View startCreative(String tenant, Start command);
    Optional<View> recover(String tenant, String project, String key, String intent);
    List<String> recentCreative(String tenant, String project);
    View pause(String tenant, String project, String id, boolean paused);
    View cancel(String tenant, String id);
    View releaseChecked(String tenant, String id, String stepId, String releaseId, boolean approved,
            String expectedWorkflowPlanDigest, CreativeReview review);
    Decision decision(String tenant, String project, String id, String stepId);
}
