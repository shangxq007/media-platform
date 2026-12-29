package com.example.platform.render.app.asset;

import com.example.platform.artifact.api.event.ArtifactMetadataEventPublisher;
import com.example.platform.artifact.api.event.AssetEnrichedEvent;
import com.example.platform.artifact.api.event.AssetMetadataReference;
import com.example.platform.artifact.app.ArtifactCatalogService;
import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository;
import com.example.platform.shared.web.TenantGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetSemanticMetadataService {
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());
    private final AssetSemanticMetadataRepository repository;
    private final ArtifactMetadataEventPublisher events;
    private final ArtifactCatalogService catalog;
    private final AssetEnrichmentService enrichment;

    public AssetSemanticMetadataService(AssetSemanticMetadataRepository repository,
            ArtifactMetadataEventPublisher events, ArtifactCatalogService catalog,
            SemanticMetadataProviderRegistry registry) {
        this.repository = repository;
        this.events = events;
        this.catalog = catalog;
        this.enrichment = new AssetEnrichmentService(registry);
    }

    /** Complete only a previously admitted pending observation. No bare-ID creation or replacement. */
    @Transactional
    public AssetEnrichedEvent completeEnrichment(String tenant, String project, String id,
                                                 String digest, SemanticCapability capability) {
        TenantGuard.assertSameTenant(tenant);
        var source = catalog.lockObservationSource(tenant, project, id, digest);
        var before = repository.lock(id).flatMap(row -> AssetObservationReader.observation(source, row))
                .filter(m -> m.status() == AssetSemanticMetadata.EnrichmentStatus.PENDING
                        || m.status() == AssetSemanticMetadata.EnrichmentStatus.IN_PROGRESS)
                .orElseThrow(() -> new IllegalStateException("Pending observation missing or changed"));
        var request = SemanticMetadataRequest.of(id, digest, source.format(), null);
        var result = enrichment.analyze(capability, request);
        if (!result.success()) throw new IllegalStateException(result.errorMessage());
        var updated = before.merge(result.semanticMetadata());
        var event = new AssetEnrichedEvent(UUID.randomUUID().toString(),
                new AssetMetadataReference(tenant, id, digest, project), source.format(),
                updated.status().name(), capability.name(), updated.updatedAt());
        try {
            repository.update(id, digest, updated.status().name(), updated.language(), JSON.writeValueAsString(updated));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid observation", invalid);
        }
        events.publish(event);
        return event;
    }
}
