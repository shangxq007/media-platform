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
                .filter(meta -> meta.status() != COMPLETE || hasEvidence(meta))
                .map(AssetSemanticMetadata::status).orElse(PENDING);
    }

    // Read-side exclusion only. Retain the original bytes and independent observations.
    static boolean generatedVector(EmbeddingReference e) {
        return "embedding-default".equals(e.provider()) && "default".equals(e.model())
                && e.vectorDimension() == 768 && e.storageUri() != null
                && e.storageUri().matches("vectors://default/emb_[0-9]{13}")
                && e.embeddingId() != null && e.embeddingId().matches("emb_[0-9]{13}")
                && e.contentHash() == null && e.processingTimeMs() == 0;
    }

    static boolean generatedOcr(DetectedText text) {
        return text.confidence() == 0.85 && text.startTimeMs() == 0 && text.endTimeMs() == 0
                && text.text() != null && text.text().startsWith("OCR text extracted from ")
                && !text.text().substring("OCR text extracted from ".length()).isBlank();
    }

    static boolean generatedVision(AssetSemanticMetadata m) {
        return m.objects().contains(new DetectedObject("person", 0.95, 1200, 0))
                && m.objects().contains(new DetectedObject("laptop", 0.88, 2500, 0))
                && m.brands().contains(new DetectedBrand("Apple", 0.78, 0, 0))
                && m.scenes().stream().anyMatch(AssetObservationReader::generatedScene);
    }

    private static boolean generatedScene(Scene s) {
        return "office".equals(s.label()) && s.confidence() == 0.92 && s.startTimeMs() == 0
                && s.endTimeMs() == 5000 && s.sceneId() != null
                && s.sceneId().matches("sc_[0-9]{13}_" + "office".hashCode());
    }

    static String searchText(AssetSemanticMetadata m) {
        if (m.status() != COMPLETE) return "";
        var terms = new LinkedHashSet<String>();
        m.transcripts().forEach(t -> terms.add(t.text()));
        m.detectedTexts().stream().filter(t -> !generatedOcr(t)).forEach(t -> terms.add(t.text()));
        boolean fixed = generatedVision(m);
        m.scenes().stream().filter(s -> !fixed || !generatedScene(s)).forEach(s -> terms.add(s.label()));
        m.objects().stream().filter(o -> !fixed || !(o.equals(new DetectedObject("person", 0.95, 1200, 0))
                || o.equals(new DetectedObject("laptop", 0.88, 2500, 0)))).forEach(o -> terms.add(o.label()));
        terms.removeIf(t -> t == null || t.isBlank());
        return String.join(" ", terms);
    }

    static boolean hasEvidence(AssetSemanticMetadata m) {
        boolean fixed = generatedVision(m);
        return !searchText(m).isEmpty() || !m.people().isEmpty()
                || m.brands().stream().anyMatch(b -> !fixed || !b.equals(new DetectedBrand("Apple", 0.78, 0, 0)))
                || m.embeddings().stream().anyMatch(e -> !generatedVector(e));
    }

    AssetSemanticMetadata lockCompleted(String tenant, String project, String id, String digest, String type, String capability) {
        var source = catalog.lockObservationSource(tenant, project, id, digest);
        if (type == null || type.isBlank() || !type.equals(source.format())) {
            throw new IllegalArgumentException("Observation source type changed");
        }
        return repository.lock(id).flatMap(row -> observation(source, row))
                .filter(m -> m.status() == COMPLETE && hasEvidence(m) && m.updatedAt() != null)
                .filter(m -> switch (SemanticCapability.valueOf(capability)) {
                    case ASR -> m.transcripts().stream().anyMatch(t -> t.text() != null && !t.text().isBlank());
                    case OCR -> m.detectedTexts().stream().anyMatch(t -> !generatedOcr(t));
                    case VISION -> !generatedVision(m) && !(m.objects().isEmpty() && m.scenes().isEmpty()
                            && m.brands().isEmpty() && m.people().isEmpty());
                    case EMBEDDING -> m.embeddings().stream().anyMatch(e -> !generatedVector(e));
                    case PROBE -> false;
                }).orElseThrow(() -> new IllegalStateException("Verified observation required"));
    }

    static Optional<AssetSemanticMetadata> observation(ArtifactCatalogEntry source, SemanticRow row) {
        return observation(source.id(), source.checksum(), row);
    }

    /** Only invoked with an already authorized exact project source window. */
    public Map<String, String> searchTerms(String tenant, String project, Map<String, String> requested) {
        var digests = catalog.confirmObservationPins(tenant, project, requested);
        var terms = new HashMap<String, String>();
        for (var row : repository.forAuthorizedWindow(digests.keySet())) {
            String digest = digests.get(row.assetId());
            if (digest == null || !digest.matches("[0-9a-f]{64}")) continue;
            observation(row.assetId(), digest, row).map(AssetObservationReader::searchText)
                    .filter(text -> !text.isEmpty()).ifPresent(text -> terms.put(row.assetId(), text));
        }
        return Map.copyOf(terms);
    }

    private static Optional<AssetSemanticMetadata> observation(String id, String digest, SemanticRow row) {
        if (!id.equals(row.assetId()) || !digest.equals(row.assetVersion()) || row.semanticJson() == null) return Optional.empty();
        try {
            var meta = JSON.readerFor(AssetSemanticMetadata.class)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .<AssetSemanticMetadata>readValue(row.semanticJson());
            return Optional.ofNullable(meta).filter(m -> matches(id, digest, m) && m.status() != null
                    && m.status().name().equals(row.status()));
        } catch (JsonProcessingException invalid) {
            return Optional.empty();
        }
    }

    private static boolean matches(String id, String digest, AssetSemanticMetadata m) {
        return m != null && id.equals(m.assetId()) && digest.equals(m.assetVersion())
                && validItems(m.transcripts()) && validItems(m.detectedTexts()) && validItems(m.scenes())
                && validItems(m.objects()) && validItems(m.people()) && validItems(m.brands())
                && validItems(m.embeddings());
    }

    private static boolean validItems(List<?> items) {
        return items != null && items.stream().allMatch(Objects::nonNull);
    }
}
