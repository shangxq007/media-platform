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

    /** No public constructor. Freeze the evaluated bytes once, outside the write transaction. */
    public static final class Observation {
        private final String tenant, project, id, digest, format, json;
        private final SemanticCapability capability;

        private Observation(String tenant, String project, String id, String digest, String format,
                            SemanticCapability capability, String json) {
            this.tenant = tenant;
            this.project = project;
            this.id = id;
            this.digest = digest;
            this.format = format;
            this.capability = capability;
            this.json = json;
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public Observation evaluate(String tenant, String project, String id, String digest, SemanticCapability capability) {
        TenantGuard.assertSameTenant(tenant);
        var source = catalog.observationSource(tenant, project, id)
                .filter(s -> s.checksum() != null && s.checksum().matches("[0-9a-f]{64}")
                        && s.checksum().equals(digest) && s.tombstonedAt() == null)
                .orElseThrow(() -> new IllegalArgumentException("Observation source unavailable"));
        repository.findById(id).flatMap(row -> AssetObservationReader.observation(source, row))
                .filter(m -> m.status() == AssetSemanticMetadata.EnrichmentStatus.PENDING
                        || m.status() == AssetSemanticMetadata.EnrichmentStatus.IN_PROGRESS)
                .orElseThrow(() -> new IllegalStateException("Pending observation missing or changed"));
        var result = enrichment.analyze(capability, SemanticMetadataRequest.of(id, digest, source.format(), null));
        if (!result.success()) throw new IllegalStateException(result.errorMessage());
        try {
            return new Observation(tenant, project, id, digest, source.format(), capability,
                    JSON.writeValueAsString(result.semanticMetadata()));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid observation", invalid);
        }
    }

    /** Retry the same evaluated result after rollback. Never invoke a provider here. */
    @Transactional
    public AssetEnrichedEvent completeEnrichment(Observation observation) {
        String tenant = observation.tenant, project = observation.project;
        String id = observation.id, digest = observation.digest;
        TenantGuard.assertSameTenant(tenant);
        var source = catalog.lockObservationSource(tenant, project, id, digest);
        if (!source.format().equals(observation.format)) throw new IllegalStateException("Source format changed");
        var before = repository.lock(id).flatMap(row -> AssetObservationReader.observation(source, row))
                .filter(m -> m.status() == AssetSemanticMetadata.EnrichmentStatus.PENDING
                        || m.status() == AssetSemanticMetadata.EnrichmentStatus.IN_PROGRESS)
                .orElseThrow(() -> new IllegalStateException("Pending observation missing or changed"));
        AssetSemanticMetadata updated;
        try {
            updated = before.merge(JSON.readValue(observation.json, AssetSemanticMetadata.class));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid observation", invalid);
        }
        var event = new AssetEnrichedEvent(UUID.randomUUID().toString(),
                new AssetMetadataReference(tenant, id, digest, project), source.format(),
                updated.status().name(), observation.capability.name(), updated.updatedAt());
        try {
            repository.update(id, digest, updated.status().name(), updated.language(), JSON.writeValueAsString(updated));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid observation", invalid);
        }
        events.publish(event);
        return event;
    }
}
