package com.example.platform.render.app.asset;

import com.example.platform.outbox.coordination.JobType;
import com.example.platform.outbox.coordination.TaskExecutionContext;
import com.example.platform.outbox.coordination.TaskHandler;
import com.example.platform.render.infrastructure.asset.SearchProjectionRepository;
import com.example.platform.sandbox.execution.TaskCapability;
import com.example.platform.shared.web.TenantGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class SearchReindexTaskHandler implements TaskHandler {
    private final AssetObservationReader observations;
    private final SearchProjectionRepository projections;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public SearchReindexTaskHandler(AssetObservationReader observations, SearchProjectionRepository projections) {
        this.observations = observations;
        this.projections = projections;
    }

    @Override public TaskCapability capability() { return TaskCapability.REINDEX; }

    @Override
    @Transactional
    public void execute(TaskExecutionContext context) {
        var job = context.job();
        var task = context.task();
        if (job == null || task == null || job.jobType() != JobType.SEARCH_REINDEX
                || !"ASSET".equals(job.aggregateType()) || !"REINDEX".equals(task.taskType())
                || !job.id().equals(context.jobId()) || !job.id().equals(task.jobId())
                || !task.id().equals(context.taskId()) || task.capability() != capability()
                || context.capability() != capability() || job.payloadJson() == null
                || !job.payloadJson().equals(context.payload())) throw new IllegalArgumentException("Invalid reindex job");
        com.fasterxml.jackson.databind.JsonNode intent;
        try {
            intent = JSON.readTree(context.payload());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid reindex intent", ex);
        }
        for (var key : java.util.List.of("reason", "status", "projectId", "tenantId", "assetId",
                "digest", "assetType", "capability", "updatedAt")) {
            if (!intent.path(key).isTextual() || intent.get(key).textValue().isBlank())
                throw new IllegalArgumentException("Missing reindex scope");
        }
        if (!"asset.enriched".equals(intent.get("reason").textValue())
                || !"COMPLETE".equals(intent.get("status").textValue())
                || !intent.get("tenantId").textValue().equals(job.tenantId())
                || !intent.get("projectId").textValue().equals(job.projectId())
                || !intent.get("assetId").textValue().equals(job.aggregateId()))
            throw new IllegalArgumentException("Search intent scope mismatch");
        TenantGuard.assertSameTenant(job.tenantId());
        var current = observations.lockCompleted(job.tenantId(), job.projectId(), job.aggregateId(),
                intent.get("digest").textValue(), intent.get("assetType").textValue(), intent.get("capability").textValue());
        if (!current.updatedAt().toString().equals(intent.get("updatedAt").textValue()))
            throw new IllegalStateException("Superseded search intent");
        projections.indexObservation(job.tenantId(), job.projectId(), current.assetId(),
                AssetObservationReader.searchText(current));
    }
}
