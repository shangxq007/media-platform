package com.example.platform.render.infrastructure.asset.provider;

import com.example.platform.render.app.capability.CapabilityCatalogService;
import com.example.platform.render.domain.producer.Producer;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InactiveProducerTest {
    @Test void unavailableAdaptersCannotBeResolvedOrClaimAnEmptySuccess() {
        List<Producer> adapters = List.of(new WhisperProducer(), new RemotionProducer(),
                new RealAsrTaskHandler(null, null), new VisionTaskHandler(null, null),
                new EmbeddingTaskHandler(null, null), new OcrTaskHandler(null, null));
        var catalog = new CapabilityCatalogService(adapters);
        for (var adapter : adapters) {
            var descriptor = adapter.descriptor();
            assertFalse(descriptor.enabled());
            assertTrue(catalog.resolve(descriptor.capability()).isEmpty());
            assertTrue(catalog.resolvePreferred(descriptor.capability()).isEmpty());
            var result = adapter.execute(null);
            assertFalse(result.success());
            assertTrue(result.producedProductIds().isEmpty());
            assertEquals("CAPABILITY_UNAVAILABLE", result.error());
        }
    }
}
