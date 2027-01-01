package com.example.platform.web.assets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.artifact.domain.ArtifactCatalogEntry;

import com.example.platform.render.app.asset.AssetObservationReader;
import com.example.platform.render.app.asset.SemanticMetadataProviderRegistry;
import com.example.platform.render.domain.asset.semantic.*;
import com.example.platform.web.assets.AssetEnrichmentController.ProviderInfo;
import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssetEnrichmentControllerTest {
    private final SemanticMetadataProviderRegistry registry = new SemanticMetadataProviderRegistry();
    private final AssetObservationReader service = mock(AssetObservationReader.class);
    private final AssetEnrichmentController controller = new AssetEnrichmentController(
            service, registry, mock(ArtifactProjectAuthorizationPort.class));

    AssetEnrichmentControllerTest() {
        var entry = mock(ArtifactCatalogEntry.class);
        when(entry.id()).thenReturn("clip");
        when(service.source("p", "clip")).thenReturn(Optional.of(entry));
    }

    private SemanticMetadataProvider register(String name, SemanticCapability capability) {
        var provider = mock(SemanticMetadataProvider.class);
        when(provider.providerName()).thenReturn(name);
        when(provider.capability()).thenReturn(capability);
        when(provider.supports(any())).thenThrow(new IllegalStateException("unavailable"));
        registry.register(provider);
        return provider;
    }

    private void check(ProviderInfo... expected) {
        for (int i = 0; i < 2; i++) {
            assertEquals(List.of(expected), controller.listProviders("p", "clip").getBody());
        }
        for (var capability : SemanticCapability.values()) {
            for (var provider : registry.resolveByCapability(capability)) {
                verify(provider, never()).supports(any());
                verify(provider, never()).analyze(any());
            }
        }
    }

    @Test void reverseAndReplacement() {
        check();
        register("voice", SemanticCapability.ASR);
        check(new ProviderInfo("ASR"));
        register("info", SemanticCapability.PROBE);
        check(new ProviderInfo("ASR"), new ProviderInfo("PROBE"));
        register("voice", SemanticCapability.PROBE);
        check(new ProviderInfo("PROBE"));
    }

    @Test void differentCapabilities() {
        register("info", SemanticCapability.PROBE);
        register("voice", SemanticCapability.ASR);
        check(new ProviderInfo("PROBE"), new ProviderInfo("ASR"));
    }

    @Test void statusContainsOnlyThePinnedIdentityAndOutcome() {
        var source = service.source("p", "clip").orElseThrow();
        when(source.checksum()).thenReturn("digest");
        when(service.status(source)).thenReturn(AssetSemanticMetadata.EnrichmentStatus.PENDING);
        register("internal", SemanticCapability.ASR);
        assertEquals(new AssetEnrichmentController.EnrichmentStatusResponse("clip", "digest", "PENDING"),
                controller.status("p", "clip").getBody());
        assertEquals(3, AssetEnrichmentController.EnrichmentStatusResponse.class.getRecordComponents().length);
        assertEquals(1, ProviderInfo.class.getRecordComponents().length);
    }

    @Test void changedSourceCannotReleaseProviderList() {
        var original = service.source("p", "clip");
        when(service.source("p", "clip")).thenReturn(original).thenReturn(Optional.empty());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.listProviders("p", "clip"));
    }
}
