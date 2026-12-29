package com.example.platform.render.infrastructure;

import com.example.platform.render.infrastructure.effects.EffectProviderRouter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EffectMappingServiceFailClosedTest {

    @Test
    void historicalConcreteMappingsDoNotClaimGenericProviderSupport() {
        EffectMappingService mappings = new EffectMappingService(new EffectTaxonomyMappingService());

        for (EffectDescriptor descriptor : mappings.getAllDescriptors()) {
            assertFalse(descriptor.providerKeys().contains("provider"), descriptor.effectKey());
            assertEquals(new HashSet<>(descriptor.providerKeys()).size(),
                    descriptor.providerKeys().size(), descriptor.effectKey());
        }
        assertEquals(List.of("ofx"), mappings.getDescriptor("video.particle_overlay")
                .orElseThrow().providerKeys());
    }

    @Test
    void missingCatalogProviderMappingsRemainEmpty() {
        EffectMappingService mappings = new EffectMappingService(new EffectTaxonomyMappingService());
        var router = new EffectProviderRouter(mappings);
        assertTrue(mappings.getDescriptor("video.unbound").isEmpty());
        assertTrue(router.resolveProviderForEffect("video.unbound", Set.of()).isEmpty());
        assertTrue(new EffectTaxonomyMappingService().validateTaxonomyConsistency(
                mappings.getAllDescriptors()).isEmpty());
        for (String key : List.of("video.dash_drm", "video.shotstack_template",
                "video.remotion_template", "video.blender_scene")) {
            var descriptor = mappings.getDescriptor(key).orElseThrow();
            assertFalse(descriptor.isEffect());
            assertTrue(descriptor.providerKeys().isEmpty());
            assertTrue(router.resolveProviderForEffect(key, Set.of()).isEmpty());
            assertEquals(EffectProviderRouter.Status.UNAVAILABLE, router.status(key));
        }
    }

    @Test
    void routerUsesIndependentOfxMappingWithoutGenericAlias() {
        EffectMappingService mappings = new EffectMappingService(new EffectTaxonomyMappingService());
        EffectProviderRouter router = new EffectProviderRouter(mappings);

        assertEquals("ofx", router.resolveProviderForEffect(
                "video.blur", Set.of("ofx", "provider")).orElseThrow());
    }
}
