package com.example.platform.render.app.asset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.render.infrastructure.asset.provider.MockWhisperAsrProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AssetEnrichmentServiceTest {

    private SemanticMetadataProviderRegistry registry;
    private final SemanticMetadataRequest request =
            SemanticMetadataRequest.of("asset_1", "digest", "VIDEO", "fixture");
    private AssetEnrichmentService service;

    @BeforeEach
    void setUp() {
        registry = new SemanticMetadataProviderRegistry();
        service = new AssetEnrichmentService(registry);
    }

    @Test
    void shouldRegisterAndResolveAsrProvider() {
        var whisper = new MockWhisperAsrProvider();
        registry.register(whisper);

        assertEquals(1, registry.providerCount());
        assertTrue(registry.findFirst(SemanticCapability.ASR).isPresent());
    }

    @Test
    void shouldRegisterProviderAndRunEnrichment() {
        var whisper = new MockWhisperAsrProvider();
        registry.register(whisper);

        var result = service.analyze(SemanticCapability.ASR, request);
        assertTrue(result.success());
        var meta = result.semanticMetadata();
        assertEquals("asset_1", meta.assetId());
        assertEquals("digest", meta.assetVersion());
        assertEquals(AssetSemanticMetadata.EnrichmentStatus.COMPLETE, meta.status());
        assertFalse(meta.transcripts().isEmpty());
        var initial = AssetSemanticMetadata.empty("asset_1", "digest");
        assertEquals(AssetSemanticMetadata.EnrichmentStatus.PENDING, initial.status());
        var combined = initial.merge(meta);
        assertEquals(AssetSemanticMetadata.EnrichmentStatus.COMPLETE, combined.status());
        assertEquals(meta.transcripts(), combined.merge(meta).transcripts());
        assertThrows(IllegalArgumentException.class,
                () -> AssetSemanticMetadata.empty("asset_1", "wrong").merge(meta));
    }

    @Test void missingOrUnsupportedDoesNotComplete() {
        for (var capability : SemanticCapability.values()) {
            var result = service.analyze(capability, request);
            assertFalse(result.success());
            assertEquals("CAPABILITY_UNAVAILABLE", result.errorMessage());
            assertNull(result.semanticMetadata());
        }
        registry.register(new MockWhisperAsrProvider());
        assertFalse(service.analyze(SemanticCapability.ASR,
                SemanticMetadataRequest.of("asset_1", "digest", "IMAGE", "fixture")).success());
    }

    @Test void failureAndWrongVersionNeverProduceOutput() {
        var provider = mock(SemanticMetadataProvider.class);
        when(provider.providerName()).thenReturn("mock-whisper-asr");
        when(provider.capability()).thenReturn(SemanticCapability.ASR);
        when(provider.supports(request)).thenReturn(true);
        registry.register(provider);
        var wrong = new MockWhisperAsrProvider().analyze(
                SemanticMetadataRequest.of("asset_1", "other", "VIDEO", "fixture"));
        when(provider.analyze(request)).thenReturn(SemanticMetadataResult.failure("mock-whisper-asr", "failed"))
                .thenReturn(wrong);
        for (String reason : java.util.List.of("ANALYSIS_FAILED", "UNVERIFIED_OBSERVATION")) {
            var result = service.analyze(SemanticCapability.ASR, request);
            assertFalse(result.success());
            assertEquals(reason, result.errorMessage());
            assertNull(result.semanticMetadata());
        }
    }

    @Test void transcriptCannotSmuggleVectorsOrImpersonateAnotherProvider() {
        var provider = mock(SemanticMetadataProvider.class);
        when(provider.providerName()).thenReturn("speaker");
        when(provider.capability()).thenReturn(SemanticCapability.ASR);
        when(provider.supports(request)).thenReturn(true);
        registry.register(provider);
        for (String origin : java.util.List.of("speaker", "someone-else")) {
            var result = new AssetSemanticMetadata(request.assetId(), request.assetVersion(),
                    AssetSemanticMetadata.EnrichmentStatus.COMPLETE, "en",
                    java.util.List.of(Transcript.of(origin, "en", "speech", 1, java.util.List.of())),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    origin.equals("speaker") ? java.util.List.of(EmbeddingReference.of("other", "x", 1, "uri"))
                            : java.util.List.of(), java.time.Instant.now(), java.time.Instant.now());
            when(provider.analyze(request)).thenReturn(SemanticMetadataResult.success(result, "speaker"));
            var refused = service.analyze(SemanticCapability.ASR, request);
            assertEquals("UNVERIFIED_OBSERVATION", refused.errorMessage());
            assertNull(refused.semanticMetadata());
        }
    }
}
