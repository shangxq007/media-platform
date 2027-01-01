package com.example.platform.render.api;

import com.example.platform.render.infrastructure.EffectMappingService;
import org.springframework.beans.factory.BeanFactory;

import static org.junit.jupiter.api.Assertions.*;

/** Inspect the live registry without passing implementation descriptors out of Render. */
public final class EffectMappingFixture {
    private final EffectMappingService registry;

    public EffectMappingFixture(BeanFactory context) {
        registry = context.getBean(EffectMappingService.class);
    }

    public void assertCategory(String key, String expected) {
        assertEquals(expected, registry.getDescriptor(key).orElseThrow().taxonomyCategory());
    }

    public void assertNotEffect(String key) {
        assertEquals(Boolean.FALSE, registry.getDescriptor(key).orElseThrow().isEffect());
    }

    public Runnable checkForShadowing(String builtin, String unbound) {
        var original = registry.getDescriptor(builtin).orElseThrow();
        return () -> {
            assertTrue(registry.getDescriptor(unbound).isEmpty());
            assertEquals(original, registry.getDescriptor(builtin).orElseThrow());
        };
    }
}
