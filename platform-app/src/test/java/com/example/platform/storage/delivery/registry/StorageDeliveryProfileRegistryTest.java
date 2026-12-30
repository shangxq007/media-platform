package com.example.platform.storage.delivery.registry;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.storage.delivery.contract.*;
import org.junit.jupiter.api.Test;

class StorageDeliveryProfileRegistryTest {

    @Test
    void diagnosticsRegisterOnlyPreviewAndRustFsLab() {
        var registry = StorageDeliveryProfileRegistry.fromCanonicalCatalog();
        assertEquals(java.util.List.of(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL,
                StorageDeliveryProfileId.LAB_RUSTFS_S3_SIGNED_URL),
                registry.profiles().stream().map(StorageDeliveryProfile::id).toList());
        var all = new java.util.ArrayList<>(registry.profiles());
        var examples = StorageDeliveryDesignExamples.profiles();
        assertEquals(5, examples.size());
        all.addAll(examples);
        var complete = new StorageDeliveryProfileRegistry(all);
        assertEquals(7, complete.profileCount());
        assertEquals(7, complete.snapshot().profileCount());
        assertTrue(complete.validationResult().valid());
        assertEquals(registry.snapshot().enabledProfileIds(), complete.snapshot().enabledProfileIds());
        assertEquals(registry.snapshot().runtimeSelectableProfileIds(), complete.snapshot().runtimeSelectableProfileIds());
        for (var example : examples) {
            assertFalse(registry.contains(example.id()));
            assertTrue(example.isDesignOnly());
            assertFalse(example.enabled());
            assertFalse(example.runtimeSelectable());
            var invalid = new StorageDeliveryProfile(example.id(), example.status(), true, true,
                    example.provider(), example.backend(), example.accessMode(), example.accessDescriptorType(),
                    example.capabilities(), example.securityPolicy());
            var errors = new com.example.platform.storage.delivery.validation.StorageDeliveryProfileValidator()
                    .validate(invalid).errors().stream().map(StorageDeliveryProfileValidationIssue::code).toList();
            assertTrue(errors.contains("DESIGN_PROFILE_CANNOT_BE_RUNTIME_SELECTABLE"));
            assertTrue(errors.contains("DISABLED_PROFILE_CANNOT_BE_ENABLED"));
        }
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
        assertTrue(registry.findById(new StorageDeliveryProfileId("export-bundle-r2")).isEmpty());
        var bundle = StorageDeliveryDesignExamples.exportBundleR2();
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
        var lab = registry.findById(StorageDeliveryProfileId.LAB_RUSTFS_S3_SIGNED_URL).orElseThrow();
        assertFalse(lab.enabled());
        assertFalse(lab.runtimeSelectable());
        var retired = new StorageDeliveryProfileId("lab-opendal-fs-internal");
        assertTrue(registry.findById(retired).isEmpty());
        assertFalse(registry.contains(retired));
        assertThrows(IllegalArgumentException.class, () -> StorageProviderType.valueOf("OPENDAL"));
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
        var bundle = StorageDeliveryDesignExamples.exportBundleR2();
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
        assertEquals(2, snapshot.profileCount());
        assertEquals(StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL, snapshot.defaultProfileId());
        assertFalse(snapshot.runtimeSelectableProfileIds().isEmpty());
    }
}
