package com.example.platform.extension.app;

import com.example.platform.extension.api.port.ExtensionQueries;
import com.example.platform.extension.api.port.ProviderContributions;
import com.example.platform.extension.domain.ExtensionTrustLevel;
import com.example.platform.extension.runtime.PluginRuntimeProviderBinding;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Registration, metadata and audit share one snapshot. Only the typed runtime executes a binding. */
@Service
public class ExtensionRegistryService implements ProviderContributions, ExtensionQueries {
    private final ExtensionAuditService auditService;
    private final Map<String, Registration> active = new HashMap<>();
    private final Map<String, List<ExtensionVersionRecord>> history = new HashMap<>();

    public ExtensionRegistryService(ExtensionAuditService auditService) {
        this.auditService = auditService;
    }

    @Override
    public synchronized void registerProviderExtension(String key, PluginRuntimeProviderBinding extension,
            ExtensionTrustLevel trust, String actor) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Extension key must not be blank");
        if (extension == null) throw new IllegalArgumentException("Extension must not be null");
        String version = Objects.requireNonNull(extension.version(), "version");
        String type = Objects.requireNonNull(extension.providerType(), "extensionType");
        Objects.requireNonNull(extension.resourceLimits(), "resourceLimits");
        var current = active.get(key);
        var info = new ExtensionInfo(key, version, type, "PROVIDER", "ACTIVE", trust.name());
        var record = new ExtensionVersionRecord(version, type, info.category(), OffsetDateTime.now(), actor);
        var next = new Registration(new RegisteredBinding(extension, version, trust), info, record);
        auditService.recordRegistration(key, version, trust.name(), actor, Map.of(
                "type", type, "action", current == null ? "REGISTER" : "UPGRADE", "trustLevel", trust.name()));
        if (current != null) history.computeIfAbsent(key, k -> new ArrayList<>()).add(current.version());
        active.put(key, next);
    }

    public synchronized boolean unloadExtension(String key, String actor) {
        var removed = active.remove(Objects.requireNonNull(key));
        if (removed == null) return false;
        removed.binding().instance().onUnload();
        auditService.recordUnload(key, removed.info().version(), actor);
        return true;
    }

    @Override
    public synchronized List<ExtensionInfo> listExtensions() {
        return active.values().stream().map(Registration::info).toList();
    }

    @Override
    public synchronized Optional<ExtensionInfo> getExtension(String key) {
        return Optional.ofNullable(active.get(Objects.requireNonNull(key))).map(Registration::info);
    }

    public synchronized List<ExtensionVersionRecord> getVersionHistory(String key) {
        return List.copyOf(history.getOrDefault(Objects.requireNonNull(key), List.of()));
    }

    @Override
    public PluginRuntimeProviderBinding findProviderBinding(String key) {
        return activeBinding(key).map(RegisteredBinding::instance).orElse(null);
    }

    public synchronized Optional<RegisteredBinding> activeBinding(String key) {
        return Optional.ofNullable(active.get(Objects.requireNonNull(key))).map(Registration::binding);
    }

    private record Registration(RegisteredBinding binding, ExtensionInfo info, ExtensionVersionRecord version) {}

    public record RegisteredBinding(PluginRuntimeProviderBinding instance, String version, ExtensionTrustLevel trust) {}

    public record ExtensionVersionRecord(String version, String extensionType, String category,
            OffsetDateTime registeredAt, String registeredBy) {}
}
