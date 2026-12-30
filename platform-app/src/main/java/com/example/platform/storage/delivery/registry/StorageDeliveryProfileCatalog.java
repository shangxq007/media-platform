package com.example.platform.storage.delivery.registry;

import com.example.platform.storage.delivery.contract.*;
import java.util.List;

public final class StorageDeliveryProfileCatalog {
    private StorageDeliveryProfileCatalog() {}

    public static List<StorageDeliveryProfile> canonicalProfiles() {
        return List.of(StorageDeliveryProfile.previewR2SignedUrl(), labOpenDalFsInternal(), labRustFsS3SignedUrl());
    }

    public static StorageDeliveryProfile labOpenDalFsInternal() {
        return new StorageDeliveryProfile(StorageDeliveryProfileId.LAB_OPENDAL_FS_INTERNAL,
            StorageDeliveryProfileStatus.EXPERIMENTAL, false, false,
            StorageProviderType.OPENDAL, StorageBackendType.LOCAL_FS,
            StorageAccessMode.INTERNAL_STREAM, AccessDescriptorContractType.INTERNAL_STREAM,
            StorageDeliveryProfileCapabilities.internalStreamLab(), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }

    public static StorageDeliveryProfile labRustFsS3SignedUrl() {
        return new StorageDeliveryProfile(StorageDeliveryProfileId.LAB_RUSTFS_S3_SIGNED_URL,
            StorageDeliveryProfileStatus.LAB_ONLY, false, false,
            StorageProviderType.S3_COMPATIBLE, StorageBackendType.RUSTFS,
            StorageAccessMode.SIGNED_URL, AccessDescriptorContractType.SIGNED_URL,
            StorageDeliveryProfileCapabilities.signedUrlR2Preview(), StorageDeliveryProfileSecurityPolicy.internalOnly());
    }
}
