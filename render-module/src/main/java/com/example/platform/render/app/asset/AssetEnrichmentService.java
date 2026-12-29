package com.example.platform.render.app.asset;

import com.example.platform.render.domain.asset.semantic.*;
import java.util.Objects;

/** Evaluate a single requested capability without writing or replacing stored observations. */
final class AssetEnrichmentService {
    private final SemanticMetadataProviderRegistry registry;

    AssetEnrichmentService(SemanticMetadataProviderRegistry registry) {
        this.registry = registry;
    }

    SemanticMetadataResult analyze(SemanticCapability capability, SemanticMetadataRequest request) {
        var provider = registry.resolveByCapability(capability).stream()
                .filter(p -> p.supports(request)).findFirst();
        if (provider.isEmpty()) return SemanticMetadataResult.failure(null, "CAPABILITY_UNAVAILABLE");
        var selected = provider.get();
        var result = selected.analyze(request);
        if (result == null || !result.success()) {
            return SemanticMetadataResult.failure(selected.providerName(), "ANALYSIS_FAILED");
        }
        var meta = result.semanticMetadata();
        if (meta == null || meta.status() != AssetSemanticMetadata.EnrichmentStatus.COMPLETE
                || selected.providerName() == null || !selected.providerName().equals(result.providerName())
                || !Objects.requireNonNull(request.assetId()).equals(meta.assetId())
                || !Objects.requireNonNull(request.assetVersion()).equals(meta.assetVersion())
                || !hasObservation(capability, meta)) {
            return SemanticMetadataResult.failure(selected.providerName(), "UNVERIFIED_OBSERVATION");
        }
        return result;
    }

    private static boolean hasObservation(SemanticCapability capability, AssetSemanticMetadata meta) {
        return switch (capability) {
            case ASR -> meta.transcripts().stream().anyMatch(t -> t.text() != null && !t.text().isBlank());
            case OCR -> meta.detectedTexts().stream().anyMatch(t -> t.text() != null && !t.text().isBlank());
            case VISION -> !meta.objects().isEmpty() || !meta.scenes().isEmpty()
                    || !meta.people().isEmpty() || !meta.brands().isEmpty();
            case EMBEDDING -> !meta.embeddings().isEmpty();
            case PROBE -> false; // Technical facts come from the Artifact probe, outside this SPI.
        };
    }
}
