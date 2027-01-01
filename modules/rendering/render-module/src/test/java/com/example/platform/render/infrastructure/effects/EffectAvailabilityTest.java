package com.example.platform.render.infrastructure.effects;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EffectAvailabilityTest {
    @Test
    void catalogStatusUsesTheSameSelectionAsExecution() {
        var catalog = mock(com.example.platform.render.infrastructure.EffectMappingService.class);
        var router = new EffectProviderRouter(catalog);
        var descriptor = mock(com.example.platform.render.infrastructure.EffectDescriptor.class);
        assertEquals(EffectProviderRouter.Status.UNKNOWN, router.status("x"));
        when(catalog.getDescriptor("x")).thenReturn(java.util.Optional.of(descriptor));
        assertEquals(EffectProviderRouter.Status.UNAVAILABLE, router.status("x"));
        when(descriptor.providerKeys()).thenReturn(java.util.List.of("mlt", "gstreamer"));
        assertEquals(EffectProviderRouter.Status.AVAILABLE, router.status("x"));
        assertEquals("gstreamer", router.resolveProviderForEffect("x", java.util.Set.of()).orElseThrow());
        assertEquals("mlt", router.resolveProviderForEffect("x", java.util.Set.of("mlt")).orElseThrow());
    }
}
