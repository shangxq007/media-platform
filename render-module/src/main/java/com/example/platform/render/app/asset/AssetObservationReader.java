package com.example.platform.render.app.asset;

import static com.example.platform.render.domain.asset.semantic.AssetSemanticMetadata.EnrichmentStatus.*;

import com.example.platform.artifact.app.ArtifactCatalogService;
import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.render.domain.asset.semantic.AssetSemanticMetadata.EnrichmentStatus;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository;
import com.example.platform.render.infrastructure.asset.AssetSemanticMetadataRepository.SemanticRow;
import com.example.platform.shared.web.TenantContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class AssetObservationReader {
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());
    private final AssetSemanticMetadataRepository repository;
    private final ArtifactCatalogService catalog;

    public AssetObservationReader(AssetSemanticMetadataRepository repository, ArtifactCatalogService catalog) {
        this.repository = repository;
        this.catalog = catalog;
    }

    public Optional<ArtifactCatalogEntry> source(String projectId, String assetId) {
        return catalog.observationSource(TenantContext.get(), projectId, assetId).filter(AssetObservationReader::usable);
    }

    private static boolean usable(ArtifactCatalogEntry source) {
        return source.isUsable() && source.checksum() != null && source.checksum().matches("[0-9a-f]{64}")
                && source.format() != null && !source.format().isBlank();
    }

    /** An absent or unverifiable observation is not evidence of execution. Never repair it on read. */
    public EnrichmentStatus status(ArtifactCatalogEntry source) {
        // Before receipts, an empty COMPLETE cannot distinguish zero results from no execution.
        return repository.findById(source.id()).flatMap(row -> observation(source, row))
                .filter(meta -> meta.status() != COMPLETE || !empty(meta))
                .map(AssetSemanticMetadata::status).orElse(PENDING);
    }

    private static boolean empty(AssetSemanticMetadata m) {
        return m.transcripts().isEmpty() && m.detectedTexts().isEmpty() && m.scenes().isEmpty()
                && m.objects().isEmpty() && m.people().isEmpty() && m.brands().isEmpty() && m.embeddings().isEmpty();
    }

    private static Optional<AssetSemanticMetadata> observation(ArtifactCatalogEntry source, SemanticRow row) {
        if (!source.id().equals(row.assetId()) || !source.checksum().equals(row.assetVersion()) || row.semanticJson() == null) return Optional.empty();
        try {
            var meta = JSON.readerFor(AssetSemanticMetadata.class)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .<AssetSemanticMetadata>readValue(row.semanticJson());
            return Optional.ofNullable(meta).filter(m -> matches(source, m) && m.status() != null
                    && m.status().name().equals(row.status()));
        } catch (JsonProcessingException invalid) {
            return Optional.empty();
        }
    }

    private static boolean matches(ArtifactCatalogEntry source, AssetSemanticMetadata m) {
        return m != null && source.id().equals(m.assetId()) && source.checksum().equals(m.assetVersion())
                && validItems(m.transcripts()) && validItems(m.detectedTexts()) && validItems(m.scenes())
                && validItems(m.objects()) && validItems(m.people()) && validItems(m.brands())
                && validItems(m.embeddings());
    }

    private static boolean validItems(List<?> items) {
        return items != null && items.stream().allMatch(Objects::nonNull);
    }
}
