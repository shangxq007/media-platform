package com.example.platform.render.app.asset;

import com.example.platform.outbox.coordination.PlatformCoordinationService;
import com.example.platform.outbox.coordination.JobType;
import com.example.platform.sandbox.execution.TaskCapability;
import com.example.platform.artifact.api.event.AssetEnrichedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Consumes asset domain events and triggers search reindex jobs.
 *
 * <p>This consumer does NOT execute the reindex directly. It creates a
 * platform_job with a REINDEX delivery intent. Execution lifecycle authority is deliberately
 * absent from the outbox coordination module.</p>
 */
@Component
public class AssetSearchConsumer {

    private final PlatformCoordinationService coordinationService;
    private final AssetObservationReader observations;

    public AssetSearchConsumer(PlatformCoordinationService coordinationService, AssetObservationReader observations) {
        this.coordinationService = coordinationService;
        this.observations = observations;
    }

    @EventListener
    @org.springframework.transaction.annotation.Transactional
    public void onAssetEnriched(AssetEnrichedEvent event) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(event.tenantId());
        var current = observations.lockCompleted(event.tenantId(), event.projectId(), event.assetId(),
                event.assetVersion(), event.assetType(), event.capabilities());
        if (!current.updatedAt().equals(event.updatedAt())) throw new IllegalArgumentException("Stale enrichment event");
        try {
            String payload = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    new java.util.TreeMap<>(java.util.Map.of(
                            "assetId", event.assetId(), "tenantId", event.tenantId(), "projectId", event.projectId(),
                            "digest", event.assetVersion(), "assetType", event.assetType(), "reason", "asset.enriched", "status", event.enrichmentStatus(),
                            "capability", event.capabilities(), "updatedAt", event.updatedAt().toString())));
            coordinationService.createJobWithTaskOnce(event.factKey(), JobType.SEARCH_REINDEX, "ASSET", event.assetId(),
                    event.tenantId(), event.projectId(), payload, "REINDEX", TaskCapability.REINDEX);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid search intent", invalid);
        }
    }
}
