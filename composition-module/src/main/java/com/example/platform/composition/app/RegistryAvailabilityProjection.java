package com.example.platform.composition.app;

import com.example.platform.composition.domain.CompositionModels.*;
import org.springframework.stereotype.Component;
import com.example.platform.extension.api.port.CompatibleRegistration;
import java.util.*;

@Component
public final class RegistryAvailabilityProjection implements CompositionProviderBoundCapabilityAuthority {
    private final CompatibleRegistration registrations;
    private final Map<String, CapabilityAvailability> entries = new LinkedHashMap<>();
    // Composition cannot yet materialize this output. A plugin declaration cannot add an adapter.
    private static final Map<String, String> PENDING_PLATFORM_DISPATCH = Map.of(
            "media.transcode:1.0", "MATERIALIZATION_REQUIRED: no typed output adapter is registered");

    public RegistryAvailabilityProjection(CompatibleRegistration registrations) {
        this.registrations = registrations;
        // Public contract allowlist only. Registry eligibility does not reserve a Worker or quote a price.
        register(new CapabilityAvailability("media.cover-image", "1.0", new ContractRef("Artifact", "1"), new ContractRef("Artifact", "1"), Set.of("image"), Set.of("video/mp4", "video/webm", "video/quicktime", "video/x-matroska"), Set.of(ExecutionMode.ASYNCHRONOUS), Availability.UNAVAILABLE, "Artifact-sourced cover capability", null, new Reliability(true, true, 3), Set.of("media.template"), Set.of("media.application")));
        // Capabilities expose only the platform Artifact contract. Raw provider
        // output remains behind the explicit materialization boundary.
        register(new CapabilityAvailability("media.transcode", "1.0", new ContractRef("Artifact", "1"), new ContractRef("Artifact", "1"), Set.of("video"), Set.of("video/mp4", "video/webm"), Set.of(ExecutionMode.ASYNCHRONOUS, ExecutionMode.BATCH), Availability.UNAVAILABLE, "MATERIALIZATION_REQUIRED: no typed output adapter is registered", null, new Reliability(true, true, 3), Set.of("media.template"), Set.of("media.application")));
        register(new CapabilityAvailability("media.thumbnail", "1.0", new ContractRef("Artifact", "1"), new ContractRef("Artifact", "1"), Set.of("image"), Set.of("video/mp4"), Set.of(ExecutionMode.ASYNCHRONOUS), Availability.UNAVAILABLE, "Create a representative thumbnail", null, new Reliability(true, true, 2), Set.of("media.template"), Set.of("media.application")));
    }
    private void register(CapabilityAvailability c) { entries.put(c.capabilityId()+":"+c.version(), c); }
    public List<CapabilityAvailability> publicAvailability() { return entries.values().stream().map(this::project).sorted(Comparator.comparing(CapabilityAvailability::capabilityId).thenComparing(CapabilityAvailability::version)).toList(); }
    private Optional<CapabilityAvailability> contract(String id, String version) {
        return entries.values().stream().filter(c -> c.capabilityId().equals(id)
                && com.example.platform.composition.domain.CompositionVersionRange.check(version, c.version()).equals("OK"))
                .min(Comparator.comparing(CapabilityAvailability::version));
    }

    public Optional<CapabilityAvailability> resolve(String id, String version) {
        return contract(id, version).map(this::project);
    }
    @Override public Optional<ProviderBoundCapability> resolveProviderBound(String id, String version) {
        var capability = contract(id, version);
        if (capability.isEmpty()) return Optional.empty();
        var c = capability.get();
        var candidate = compatibleRegistration(c);
        if (candidate.isEmpty()) return Optional.empty();
        var p = candidate.get();
        return Optional.of(new ProviderBoundCapability(c.capabilityId(), c.version(),
                p, c.version(), c.input().name(), c.input().version(),
                c.output().name(), c.output().version()));
    }
    private Optional<String> compatibleRegistration(CapabilityAvailability contract) {
        if (PENDING_PLATFORM_DISPATCH.containsKey(contract.capabilityId() + ":" + contract.version()))
            return Optional.empty();
        return registrations.find(contract.capabilityId(), contract.version(),
                contract.input().name(), contract.output().name());
    }

    private CapabilityAvailability project(CapabilityAvailability contract) {
        boolean eligible = compatibleRegistration(contract).isPresent();
        String pending = PENDING_PLATFORM_DISPATCH.get(contract.capabilityId()+":"+contract.version());
        return new CapabilityAvailability(contract.capabilityId(),contract.version(),contract.input(),contract.output(),contract.assetTypes(),contract.mediaTypes(),contract.executionModes(),
                eligible?Availability.AVAILABLE:Availability.UNAVAILABLE,
                eligible?"Compatible registration only. Worker availability, access, quota and cost require admission.":(pending!=null?pending:"No eligible compatible registration"),
                contract.estimate(),contract.reliability(),contract.compatibleWorkflowTypes(),contract.compatibleApplicationTypes());
    }
}
