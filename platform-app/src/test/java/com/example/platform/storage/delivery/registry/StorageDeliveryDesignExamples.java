package com.example.platform.storage.delivery.registry;

import com.example.platform.storage.delivery.contract.*;
import java.util.List;

/** Design records exercise validation without appearing in live diagnostics. */
final class StorageDeliveryDesignExamples {
    private StorageDeliveryDesignExamples() {}

    static List<StorageDeliveryProfile> profiles() {
        return List.of(labMinioS3SignedUrl(), customerOwnedS3ExternalBucket(), exportBundleR2(),
                privateRenderArtifactsR2(), internalCacheLocal());
    }

    private static StorageDeliveryProfile labMinioS3SignedUrl() {
        return new StorageDeliveryProfile(new StorageDeliveryProfileId("lab-minio-s3-signed-url"),
            StorageDeliveryProfileStatus.DESIGN_ONLY, false, false,
            StorageProviderType.S3_COMPATIBLE, StorageBackendType.MINIO,
            StorageAccessMode.SIGNED_URL, AccessDescriptorContractType.SIGNED_URL,
            StorageDeliveryProfileCapabilities.signedUrlR2Preview(), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }

    private static StorageDeliveryProfile customerOwnedS3ExternalBucket() {
        return new StorageDeliveryProfile(StorageDeliveryProfileId.CUSTOMER_OWNED_S3_EXTERNAL_BUCKET,
            StorageDeliveryProfileStatus.DESIGN_ONLY, false, false,
            StorageProviderType.CUSTOMER_S3, StorageBackendType.EXTERNAL_S3,
            StorageAccessMode.EXTERNAL_BUCKET, AccessDescriptorContractType.EXTERNAL_BUCKET,
            new StorageDeliveryProfileCapabilities(false, false, false, false, true, false, false, false, false), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }

    static StorageDeliveryProfile exportBundleR2() {
        return new StorageDeliveryProfile(new StorageDeliveryProfileId("export-bundle-r2"),
            StorageDeliveryProfileStatus.DESIGN_ONLY, false, false,
            StorageProviderType.EXPORT_BUNDLE, StorageBackendType.R2,
            StorageAccessMode.EXPORT_BUNDLE, AccessDescriptorContractType.EXPORT_BUNDLE,
            new StorageDeliveryProfileCapabilities(true, true, false, false, false, true, false, false, false), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }

    private static StorageDeliveryProfile privateRenderArtifactsR2() {
        return new StorageDeliveryProfile(new StorageDeliveryProfileId("private-render-artifacts-r2"),
            StorageDeliveryProfileStatus.DESIGN_ONLY, false, false,
            StorageProviderType.S3_COMPATIBLE, StorageBackendType.R2,
            StorageAccessMode.NO_PUBLIC_ACCESS, AccessDescriptorContractType.NO_PUBLIC_ACCESS,
            StorageDeliveryProfileCapabilities.noPublicAccess(), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }

    private static StorageDeliveryProfile internalCacheLocal() {
        return new StorageDeliveryProfile(new StorageDeliveryProfileId("internal-cache-local"),
            StorageDeliveryProfileStatus.DESIGN_ONLY, false, false,
            StorageProviderType.INTERNAL_CACHE, StorageBackendType.LOCAL_FS,
            StorageAccessMode.NO_PUBLIC_ACCESS, AccessDescriptorContractType.NOT_USER_FACING,
            StorageDeliveryProfileCapabilities.noPublicAccess(), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }
}
