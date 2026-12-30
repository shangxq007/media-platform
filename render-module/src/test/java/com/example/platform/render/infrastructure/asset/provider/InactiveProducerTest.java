package com.example.platform.render.infrastructure.asset.provider;

import com.example.platform.render.app.capability.CapabilityCatalogService;
import com.example.platform.render.domain.producer.Producer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InactiveProducerTest {
    @Test void unavailableAdaptersCannotBeResolvedOrClaimAnEmptySuccess() {
        List<Producer> adapters = List.of(new WhisperProducer(), new RemotionProducer());
        var catalog = new CapabilityCatalogService(adapters);
        var retired = Set.of("resolve", "resolvePreferred");
        assertTrue(java.util.Arrays.stream(CapabilityCatalogService.class.getMethods())
                .noneMatch(method -> retired.contains(method.getName())));
        assertEquals(adapters.stream().map(Producer::descriptor).toList(), catalog.listCapabilities());
        for (var adapter : adapters) {
            var descriptor = adapter.descriptor();
            assertFalse(descriptor.enabled());
            var entries = catalog.catalog().get(descriptor.capability());
            assertEquals(List.of(descriptor), entries);
            assertTrue(entries.stream().noneMatch(item -> item.enabled() || item.preferred()));
            var result = adapter.execute(null);
            assertFalse(result.success());
            assertTrue(result.producedProductIds().isEmpty());
            assertEquals("CAPABILITY_UNAVAILABLE", result.error());
        }
    }

    @Test void catalogKeepsMetadataButCannotSelectOrMutateProducers() {
        var producer = org.mockito.Mockito.mock(Producer.class);
        var disabled = new com.example.platform.render.domain.capability.CapabilityDescriptor(
                "disabled", "ASR", "disabled", "Disabled", "1", "local", "ASR",
                List.of(), List.of(), true, 100, false);
        org.mockito.Mockito.when(producer.descriptor()).thenReturn(disabled);
        var catalog = new CapabilityCatalogService(List.of(producer, new WhisperProducer()));
        var entries = catalog.catalog().get("ASR");
        assertEquals(List.of(disabled, new WhisperProducer().descriptor()), entries);
        assertTrue(entries.getFirst().preferred());
        assertTrue(entries.stream().noneMatch(item -> item.enabled()));
        assertThrows(UnsupportedOperationException.class, entries::clear);
        assertThrows(UnsupportedOperationException.class, catalog.catalog()::clear);
        assertThrows(UnsupportedOperationException.class, catalog.listCapabilities()::clear);
        org.mockito.Mockito.verify(producer).descriptor();
        org.mockito.Mockito.verifyNoMoreInteractions(producer);
    }
}
