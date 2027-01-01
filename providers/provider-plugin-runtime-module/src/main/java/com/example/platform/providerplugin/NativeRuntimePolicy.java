package com.example.platform.providerplugin;

import com.example.platform.execution.composition.ExecutableTaskMembership;
import com.example.platform.workerfabric.domain.CpuArchitecture;
import com.example.platform.workerfabric.domain.PhysicalHostId;
import com.example.platform.workerfabric.domain.ProviderHardwareObservation;
import com.example.platform.workerfabric.domain.RuntimeDependencyObservation;
import com.example.platform.workerfabric.domain.WorkerRuntimeId;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Internal contribution for a self-contained runtime. The registry owns binding identity.
 * The host must not substitute its own tools or evidence for this contribution. */
public interface NativeRuntimePolicy {
    record RuntimeObservation(ProviderHardwareObservation hardware, RuntimeDependencyObservation dependencies) {}

    Path runtimeExecutable();
    Map<String, String> stageRestrictions(boolean allowFallback);
    String mandatoryRestriction(String capability, Map<String, String> restrictions);
    Set<String> usedStages(ExecutableTaskMembership member);
    Optional<RuntimeObservation> observeRuntime(WorkerRuntimeId runtime, PhysicalHostId host,
            CpuArchitecture architecture, Instant observedAt, Instant expiresAt);
}
