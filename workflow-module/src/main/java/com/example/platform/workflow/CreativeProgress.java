package com.example.platform.workflow;

import com.example.platform.workflow.run.WorkflowRunService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Authorized application projections. No workflow scheduling or proposal approval. */
public interface CreativeProgress {
    record Evidence(JsonNode intent, JsonNode target) {}
    record Transfer(UUID proposalId, int version, String contentDigest, String run, String stepDigest) {}
    record Prepared(JsonNode draft, String digest) {}
    record Snapshot(WorkflowRunService.View run, boolean cancelRequested, String definitionId,
            int version, String requestDigest, List<String> pending, Evidence evidence, JsonNode mark, Transfer transfer) {}

    record Reusable(JsonNode value, String digest) {}

    Optional<Snapshot> inspect(String tenant, String project, String id);
    Optional<Evidence> proposalSource(String tenant, String project, UUID proposal);
    Reusable reusable(WorkflowRunService.View view, String node, String action);
    Transfer handoff(String tenant, String project, String id, Function<Prepared,Transfer> save);
}
