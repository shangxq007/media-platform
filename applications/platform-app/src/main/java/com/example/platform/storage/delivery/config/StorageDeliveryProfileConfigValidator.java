package com.example.platform.storage.delivery.config;

import com.example.platform.storage.delivery.contract.*;
import com.example.platform.storage.delivery.validation.StorageDeliveryProfileValidator;
import java.util.ArrayList;
import java.util.List;

/** Offline configuration check. Does not select or enable a runtime profile. */
public class StorageDeliveryProfileConfigValidator {

    private final StorageDeliveryProfileValidator validator = new StorageDeliveryProfileValidator();

    public List<StorageDeliveryProfileValidationIssue> validate(StorageDeliveryProfileConfigProperties config) {
        List<StorageDeliveryProfileValidationIssue> issues = new ArrayList<>();

        if (config.getDefaultProfile() == null || config.getDefaultProfile().isBlank()) {
            issues.add(new StorageDeliveryProfileValidationIssue(null, "DEFAULT_PROFILE_MISSING", "Default profile is required", StorageDeliveryProfileValidationSeverity.ERROR));
        }

        if (config.getProfiles() == null || config.getProfiles().isEmpty()) {
            issues.add(new StorageDeliveryProfileValidationIssue(null, "PROFILES_MISSING", "At least one profile is required", StorageDeliveryProfileValidationSeverity.ERROR));
            return issues;
        }

        if (config.getDefaultProfile() != null && !config.getDefaultProfile().isBlank()
                && !config.getProfiles().containsKey(config.getDefaultProfile())) {
            issues.add(new StorageDeliveryProfileValidationIssue(null, "DEFAULT_PROFILE_UNKNOWN",
                    "Default profile must exist", StorageDeliveryProfileValidationSeverity.ERROR));
        }
        for (var entry : config.getProfiles().entrySet()) {
            StorageDeliveryProfileId id = null;
            StorageDeliveryProfile profile;
            try {
                id = new StorageDeliveryProfileId(entry.getKey());
                profile = toProfile(id, entry.getValue());
            } catch (IllegalArgumentException | NullPointerException malformed) {
                issues.add(new StorageDeliveryProfileValidationIssue(id, "PROFILE_CONVERSION_ERROR",
                        "Invalid profile configuration", StorageDeliveryProfileValidationSeverity.ERROR));
                continue;
            }
            issues.addAll(validator.validate(profile).errors());
        }
        return issues;
    }

    private StorageDeliveryProfile toProfile(StorageDeliveryProfileId id, StorageDeliveryProfileConfigProperties.ProfileConfig config) {
        return new StorageDeliveryProfile(
            id,
            StorageDeliveryProfileStatus.valueOf(config.getStatus()),
            config.isEnabled(),
            config.isRuntimeSelectable(),
            StorageProviderType.valueOf(config.getProvider()),
            StorageBackendType.valueOf(config.getBackend()),
            StorageAccessMode.valueOf(config.getAccessMode()),
            AccessDescriptorContractType.valueOf(config.getAccessDescriptorType()),
            toCapabilities(config.getCapabilities()),
            toSecurityPolicy(config.getSecurity())
        );
    }

    private StorageDeliveryProfileCapabilities toCapabilities(StorageDeliveryProfileConfigProperties.CapabilitiesConfig caps) {
        if (caps == null) return StorageDeliveryProfileCapabilities.noPublicAccess();
        return new StorageDeliveryProfileCapabilities(
            caps.isWriteArtifact(), caps.isReadArtifact(), caps.isPresignRead(),
            caps.isInternalStream(), caps.isExternalBucket(), caps.isExportBundle(),
            caps.isDeleteArtifact(), caps.isSupportsRangeRead(), caps.isSupportsContentMetadata()
        );
    }

    private StorageDeliveryProfileSecurityPolicy toSecurityPolicy(StorageDeliveryProfileConfigProperties.SecurityConfig sec) {
        if (sec == null) return StorageDeliveryProfileSecurityPolicy.internalOnly();
        return new StorageDeliveryProfileSecurityPolicy(
            sec.isExposeStorageReference(), sec.isExposeBucket(), sec.isExposeObjectKey(),
            sec.isExposeLocalPath(), sec.isPersistSignedUrl(), sec.isRequireTenantProjectScope(), sec.isUserFacing()
        );
    }
}
