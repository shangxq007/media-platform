package com.example.platform.extension.api.port;

import com.example.platform.shared.identity.CapabilityId;
import com.example.platform.shared.identity.ContractVersion;
import java.util.Optional;

/** Registry construction and lookup for typed provider hosts. */
public final class PluginRegistries {
    private PluginRegistries() {}
    public static PluginRegistrationPort standalone() {
        return new com.example.platform.extension.app.PluginRegistryImpl(
                new com.example.platform.extension.app.PluginDescriptorValidator(),
                new com.example.platform.extension.app.PluginHealthRegistry());
    }

    public static CompatibleRegistration lookup(CapabilityRegistryPort capabilities, PluginRegistryPort providers) {
        return (capabilityId, contractVersion, input, output) ->
                compatible(capabilities, providers, capabilityId, contractVersion, input, output);
    }

    private static Optional<String> compatible(CapabilityRegistryPort capabilities, PluginRegistryPort providers,
            String capabilityId, String contractVersion, String input, String output) {
        var id = CapabilityId.of(capabilityId);
        var version = ContractVersion.parse(contractVersion);
        // Keep registry order. Never repeat selection over a broader set of plugin packages.
        for (var implementation : capabilities.findImplementationsForContractVersion(id, version)) {
            if (!implementation.capabilityId().equals(id) || !implementation.contractVersion().equals(version))
                continue;
            var plugin = providers.findByPluginId(implementation.pluginId());
            if (plugin.isEmpty()) continue;
            var manifest = plugin.get();
            if (!manifest.pluginId().equals(implementation.pluginId())
                    || !manifest.pluginVersion().equals(implementation.implementationVersion())) continue;
            boolean compatible = manifest.capabilities().stream().anyMatch(c ->
                    c.capabilityId().equals(capabilityId)
                    && c.capabilityContractVersion().equals(contractVersion)
                    && c.inputReferenceType().equals(input)
                    && c.outputReferenceType().equals(output));
            if (!compatible || !providers.healthOf(manifest.pluginId()).eligible()) continue;
            if (capabilities.findImplementationById(implementation.implementationId()).filter(implementation::equals).isPresent()
                    && providers.findByPluginIdAndVersion(manifest.pluginId(), manifest.pluginVersion())
                            .filter(manifest::equals).isPresent()) return Optional.of(manifest.pluginId() + "@" + manifest.pluginVersion());
        }
        return Optional.empty();
    }
}
