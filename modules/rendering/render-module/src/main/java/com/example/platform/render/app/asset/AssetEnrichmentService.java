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
                || !hasObservation(capability, meta, result.providerName())) {
            return SemanticMetadataResult.failure(selected.providerName(), "UNVERIFIED_OBSERVATION");
        }
        return result;
    }

    private static boolean hasObservation(SemanticCapability capability, AssetSemanticMetadata m, String name) {
        if (name.isBlank() || m.updatedAt() == null || m.createdAt() == null) return false;
        boolean asr = !m.transcripts().isEmpty();
        boolean ocr = !m.detectedTexts().isEmpty();
        boolean vision = !m.objects().isEmpty() || !m.scenes().isEmpty()
                || !m.people().isEmpty() || !m.brands().isEmpty();
        boolean vectors = !m.embeddings().isEmpty();
        if (asr != (capability == SemanticCapability.ASR) || ocr != (capability == SemanticCapability.OCR)
                || vision != (capability == SemanticCapability.VISION)
                || vectors != (capability == SemanticCapability.EMBEDDING)) return false;
        return switch (capability) {
            case ASR -> m.transcripts().stream().allMatch(t -> name.equals(t.provider())
                    && t.text() != null && !t.text().isBlank());
            case OCR -> m.detectedTexts().stream().allMatch(t -> t.text() != null && !t.text().isBlank()
                    && !AssetObservationReader.generatedOcr(t));
            case VISION -> !AssetObservationReader.generatedVision(m) && AssetObservationReader.hasEvidence(m);
            case EMBEDDING -> m.embeddings().stream().allMatch(e -> name.equals(e.provider())
                    && !AssetObservationReader.generatedVector(e) && e.vectorDimension() > 0
                    && e.contentHash() != null && e.contentHash().equals(m.assetVersion()));
            case PROBE -> false;
        };
    }
}
