package com.example.platform.render.infrastructure.remotion;

import com.example.platform.render.domain.capability.CapabilityDescriptor;
import com.example.platform.render.infrastructure.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Contract fixtures do not register an executable provider. */
class RemotionCapabilityExtensionTest {

    @Test
    void advancedCaptionCapabilitiesAreStringConstantsNoSpIChange() {
        assertNotNull(Capabilities.CAPTION_EFFECTS);
        assertNotNull(Capabilities.CAPTION_BURN_IN);
        assertNotNull(Capabilities.TEMPLATE_RENDER);
        assertNotNull(Capabilities.PREVIEW);

        assertEquals("caption_effects", Capabilities.CAPTION_EFFECTS);
        assertEquals("caption_burn_in", Capabilities.CAPTION_BURN_IN);
        assertEquals("template_render", Capabilities.TEMPLATE_RENDER);
    }

    @Test
    void providerMetadataExtendsCapabilityWithoutSpiChange() {
        ProviderMetadata remotionMetadata = new ProviderMetadata(
                "remotion", ProviderStatus.STUB, "P1", ProviderType.RENDER,
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.CAPTION_BURN_IN,
                        Capabilities.TEMPLATE_RENDER, Capabilities.PREVIEW),
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.CAPTION_BURN_IN,
                        Capabilities.TEMPLATE_RENDER, Capabilities.PREVIEW),
                List.of(),
                List.of("multi_track", "render_3d", "vfx_composite"),
                false, "NODE", "Advanced subtitle rendering", List.of()
        );

        assertTrue(remotionMetadata.canHandleCapability(Capabilities.CAPTION_EFFECTS));
        assertTrue(remotionMetadata.canHandleCapability(Capabilities.TEMPLATE_RENDER));
        assertFalse(remotionMetadata.canHandleCapability(Capabilities.TRANSCODE),
                "Remotion should not claim transcode capability");
        assertFalse(remotionMetadata.canHandleCapability(Capabilities.RENDER_3D),
                "Remotion should not claim 3D render capability");

        assertTrue(remotionMetadata.notFor().contains("render_3d"));
        assertTrue(remotionMetadata.notFor().contains("multi_track"));
    }

    @Test
    void baselineProviderCapabilityRemainsUnchanged() {
        ProviderMetadata providerMetadata = new ProviderMetadata(
                "provider-a", ProviderStatus.PRODUCTION, "P0", ProviderType.RENDER,
                List.of(Capabilities.CAPTION_BURN_IN, Capabilities.TRANSCODE,
                        Capabilities.TRIM, Capabilities.THUMBNAIL,
                        Capabilities.EXTRACT_AUDIO, Capabilities.DEMUX, Capabilities.MUX),
                List.of(Capabilities.CAPTION_BURN_IN, Capabilities.TRANSCODE,
                        Capabilities.TRIM, Capabilities.THUMBNAIL,
                        Capabilities.EXTRACT_AUDIO, Capabilities.DEMUX, Capabilities.MUX),
                List.of(),
                List.of("render_3d", "media_pipeline"),
                true, "provider-a", "Media processing", List.of()
        );

        assertTrue(providerMetadata.canHandleCapability(Capabilities.CAPTION_BURN_IN),
                "Provider must handle baseline caption burn-in");
        assertFalse(providerMetadata.canHandleCapability(Capabilities.CAPTION_EFFECTS),
                "Provider should not claim advanced caption effects");
        assertFalse(providerMetadata.canHandleCapability(Capabilities.TEMPLATE_RENDER),
                "Provider should not claim template render");
    }

    @Test
    void capabilitySeparationBetweenProviderAndRemotion() {
        ProviderMetadata provider = new ProviderMetadata(
                "provider-a", ProviderStatus.PRODUCTION, "P0", ProviderType.RENDER,
                List.of(Capabilities.CAPTION_BURN_IN),
                List.of(Capabilities.CAPTION_BURN_IN),
                List.of(),
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.TEMPLATE_RENDER),
                true, "provider-a", "Media processing", List.of()
        );
        ProviderMetadata remotion = new ProviderMetadata(
                "remotion", ProviderStatus.STUB, "P1", ProviderType.RENDER,
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.TEMPLATE_RENDER, Capabilities.CAPTION_BURN_IN),
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.TEMPLATE_RENDER, Capabilities.CAPTION_BURN_IN),
                List.of(),
                List.of("multi_track", "render_3d"),
                false, "NODE", "Advanced subtitle", List.of()
        );

        assertTrue(provider.canHandleCapability(Capabilities.CAPTION_BURN_IN));
        assertFalse(provider.canHandleCapability(Capabilities.CAPTION_EFFECTS));
        assertTrue(remotion.canHandleCapability(Capabilities.CAPTION_EFFECTS));
        assertTrue(remotion.canHandleCapability(Capabilities.TEMPLATE_RENDER));
    }

    @Test
    void producerSpiExistsAsInterface() {
        assertDoesNotThrow(() -> {
            Class<?> spiClass = Class.forName("com.example.platform.render.domain.producer.Producer");
            assertTrue(spiClass.isInterface(), "Producer must be a stable SPI interface");
        });
    }

    @Test
    void capabilityDescriptorIsKernelOwnedDataType() {
        CapabilityDescriptor descriptor = CapabilityDescriptor.of(
                "test-cap", "test-producer", "test-backend", "MEDIA_PIPELINE"
        );

        assertEquals("test-cap:test-producer", descriptor.capabilityId());
        assertEquals("test-producer", descriptor.producerId());
        assertEquals("test-backend", descriptor.backendId());
        assertEquals("MEDIA_PIPELINE", descriptor.backendType());
        assertNotNull(descriptor.supportedRepresentations());
        assertNotNull(descriptor.producedProductTypes());
    }

    @Test
    void renderJobCanRequestAdvancedCapabilitiesWithoutModelChange() {
        RenderJob job = new RenderJob(
                "job-1", "captioned_video_export", "experiment", "1920x1080",
                List.of(), "{}", "{}", "{}", "mp4",
                List.of(Capabilities.CAPTION_EFFECTS, Capabilities.TEMPLATE_RENDER, Capabilities.CAPTION_BURN_IN),
                new RenderConstraints(3840, 2160, 60, 3600, null, null),
                true,
                List.of("remotion"),
                List.of()
        , null);

        assertTrue(job.requiredCapabilities().contains(Capabilities.CAPTION_EFFECTS));
        assertTrue(job.requiredCapabilities().contains(Capabilities.TEMPLATE_RENDER));
        assertTrue(job.requiredCapabilities().contains(Capabilities.CAPTION_BURN_IN));
        assertTrue(job.preferredProviders().contains("remotion"));
        assertEquals("experiment", job.mode(),
                "Advanced capabilities should use experiment mode until Remotion is production-ready");
    }

    @Test
    void unavailableProducersAndRetiredMediaAuthoritiesAreAbsentFromTheRuntime() {
        for (String type : List.of(
                "app.product.ProductRuntimeService", "infrastructure.product.ProductRepository",
                "infrastructure.product.ProductDependencyRepository", "app.caption.CaptionTemplateResultLookupService",
                "app.producer.ProducerRuntimeService", "app.capability.CapabilityCatalogService",
                "infrastructure.asset.provider.RemotionProducer", "infrastructure.asset.provider.WhisperProducer")) {
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.render." + type, false, getClass().getClassLoader()), type);
        }
    }
}
