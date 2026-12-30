package com.example.platform.storage.delivery.registry;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.storage.delivery.contract.*;
import org.junit.jupiter.api.Test;

class StorageDeliveryProfileRegistryTest {

    @Test
    void testCanonicalRegistryContains8Profiles() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        assertEquals(8, registry.profileCount());
    }

    @Test
    void testDefaultProfile() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        assertEquals(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL, registry.defaultProfileId());
        assertTrue(registry.defaultProfile().isPresent());
        assertEquals(StorageAccessMode.SIGNED_URL, registry.defaultProfile().get().accessMode());
        assertEquals(StorageBackendType.R2, registry.defaultProfile().get().backend());
    }

    @Test
    void testLookupById() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        assertTrue(registry.contains(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL));
        assertTrue(registry.findById(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL).isPresent());
        assertFalse(registry.contains(new StorageDeliveryProfileId("nonexistent-profile")));
    }

    @Test
    void testRegistryImmutable() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        var profiles = registry.profiles();
        assertThrows(UnsupportedOperationException.class, () -> profiles.add(null));
    }

    @Test
    void testCanonicalValidation() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        var result = registry.validationResult();
        assertNotNull(result);
        assertTrue(result.valid(), () -> result.errors().toString());
        assertEquals(java.util.List.of(), result.errors());
        var bundle = registry.findById(StorageDeliveryProfileId.EXPORT_BUNDLE_R2).orElseThrow();
        assertTrue(bundle.capabilities().exportBundle());
        assertTrue(bundle.isDesignOnly());
        assertFalse(bundle.enabled());
        assertFalse(bundle.runtimeSelectable());
        assertFalse(bundle.isUserFacing());
        var onlyPreview = java.util.List.of(registry.defaultProfileId());
        assertEquals(onlyPreview, registry.snapshot().enabledProfileIds());
        assertEquals(onlyPreview, registry.snapshot().runtimeSelectableProfileIds());
    }

    @Test
    void testLabProfilesDisabled() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        var opendal = registry.findById(StorageDeliveryProfileId.LAB_OPENDAL_FS_INTERNAL);
        assertTrue(opendal.isPresent());
        assertFalse(opendal.get().enabled());
        assertFalse(opendal.get().runtimeSelectable());
    }

    @Test
    void duplicateDefinitionsNeverOverwriteAnEarlierEntry() {
        var original = StorageDeliveryProfile.previewR2SignedUrl();
        assertThrows(IllegalArgumentException.class,
                () -> new StorageDeliveryProfileRegistry(java.util.List.of(original, original)));
    }

    @Test
    void theCatalogCanFailWithoutMislabelingValidProfiles() {
        var preview = StorageDeliveryProfile.previewR2SignedUrl();
        var bundle = StorageDeliveryProfileCatalog.exportBundleR2();
        var broken = new StorageDeliveryProfile(bundle.id(), bundle.status(), false, false,
                bundle.provider(), bundle.backend(), bundle.accessMode(), bundle.accessDescriptorType(),
                StorageDeliveryProfileCapabilities.noPublicAccess(), bundle.securityPolicy());
        var registry = new StorageDeliveryProfileRegistry(java.util.List.of(preview, broken));
        var service = new com.example.platform.storage.delivery.diagnostics.StorageDeliveryProfileDiagnosticsService(registry);
        assertFalse(service.getValidationDiagnostics().valid());
        assertEquals(java.util.List.of("EXPORT_BUNDLE_REQUIRES_EXPORT_BUNDLE"),
                service.getValidationDiagnostics().errorCodes());
        assertEquals("INVALID", service.getProfileDiagnostics(bundle.id()).orElseThrow().validationStatus());
        assertEquals("VALID", service.getProfileDiagnostics(preview.id()).orElseThrow().validationStatus());
        assertEquals(java.util.List.of("VALID", "INVALID"), service.getDiagnostics().profiles().stream()
                .map(item -> item.validationStatus()).toList());
        assertThrows(UnsupportedOperationException.class, () -> registry.validationResult().errors().clear());
    }

    @Test
    void testSnapshot() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        var snapshot = registry.snapshot();
        assertEquals(8, snapshot.profileCount());
        assertEquals(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL, snapshot.defaultProfileId());
        assertFalse(snapshot.runtimeSelectableProfileIds().isEmpty());
    }
}
