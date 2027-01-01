package com.example.platform.storage.delivery.registry;

import com.example.platform.storage.delivery.contract.*;
import com.example.platform.storage.delivery.validation.StorageDeliveryProfileValidator;
import java.util.*;

public class StorageDeliveryProfileRegistry {

    private final Map<StorageDeliveryProfileId, StorageDeliveryProfile> profiles;
    private final StorageDeliveryProfileId defaultProfileId;
    private final StorageDeliveryProfileValidationResult validationResult;

    StorageDeliveryProfileRegistry(List<StorageDeliveryProfile> catalog) {
        var entries = new LinkedHashMap<StorageDeliveryProfileId, StorageDeliveryProfile>();
        for (var profile : catalog) {
            if (entries.putIfAbsent(profile.id(), profile) != null) {
                throw new IllegalArgumentException("Duplicate profile ID");
            }
        }
        this.profiles = Collections.unmodifiableMap(entries);
        this.defaultProfileId = StorageDeliveryProfileId.PREVIEW_R2_SIGNED_URL;
        this.validationResult = new StorageDeliveryProfileValidator().validateAll(entries.values());
    }

    public static StorageDeliveryProfileRegistry fromCanonicalCatalog() {
        return new StorageDeliveryProfileRegistry(StorageDeliveryProfileCatalog.canonicalProfiles());
    }

    public StorageDeliveryProfileId defaultProfileId() { return defaultProfileId; }
    public Optional<StorageDeliveryProfile> defaultProfile() { return findById(defaultProfileId); }
    public Optional<StorageDeliveryProfile> findById(StorageDeliveryProfileId id) { return Optional.ofNullable(profiles.get(id)); }
    public boolean contains(StorageDeliveryProfileId id) { return profiles.containsKey(id); }
    public List<StorageDeliveryProfile> profiles() { return List.copyOf(profiles.values()); }
    public int profileCount() { return profiles.size(); }
    public StorageDeliveryProfileValidationResult validationResult() { return validationResult; }

    public StorageDeliveryProfileRegistrySnapshot snapshot() {
        List<StorageDeliveryProfileId> runtimeSelectable = profiles.values().stream()
            .filter(StorageDeliveryProfile::runtimeSelectable).map(StorageDeliveryProfile::id).toList();
        List<StorageDeliveryProfileId> enabled = profiles.values().stream()
            .filter(StorageDeliveryProfile::enabled).map(StorageDeliveryProfile::id).toList();
        return new StorageDeliveryProfileRegistrySnapshot(
            defaultProfileId, profiles.size(), List.copyOf(profiles.keySet()),
            runtimeSelectable, enabled, validationResult);
    }
}
