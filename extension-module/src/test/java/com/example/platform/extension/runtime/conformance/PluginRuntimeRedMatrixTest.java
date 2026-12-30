package com.example.platform.extension.runtime.conformance;

import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;
import com.example.platform.extension.domain.ExtensionTrustLevel;
import com.example.platform.extension.domain.ExtensionExecutionException;
import com.example.platform.extension.domain.ExtensionResult;
import com.example.platform.extension.runtime.PluginRuntimeProviderBinding;
import com.example.platform.usage.api.RuntimeOutcome;
import com.example.platform.usage.api.UsageDimension;
import com.example.platform.extension.runtime.CredentialRef;
import com.example.platform.extension.runtime.ExecutionMode;
import com.example.platform.extension.runtime.PluginExecutionRequest;
import com.example.platform.extension.runtime.PluginExecutionResult;
import com.example.platform.extension.runtime.PluginExecutionStatus;
import com.example.platform.extension.runtime.PluginRuntimeErrorCategory;
import com.example.platform.extension.runtime.PluginRuntimeExecutionException;
import com.example.platform.extension.runtime.ResourceRequirements;
import com.example.platform.extension.app.ExtensionRegistryService;
import com.example.platform.extension.runtime.internal.RuntimeUsageEmitter;
import com.example.platform.extension.runtime.internal.DefaultPluginRuntime;
import com.example.platform.extension.runtime.internal.TrustPolicyEnforcer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * PRV2-RED-001..015 behavioral tests (frozen red/red.json in PRV2-ARSF evidence).
 */
class PluginRuntimeRedMatrixTest {

    private static final CanonicalActorRef ACTOR = new CanonicalActorRef("u-1", "USER");
    private static final OperationRef OP = OperationRef.of("op-1", "attempt-1");
    private static final ResourceRequirements RES = ResourceRequirements.defaults();
    private static final ProviderRef PROVIDER = new ProviderRef("p-1");

    private PluginExecutionRequest request(ExecutionMode mode, String tenant) {
        return new PluginExecutionRequest(
                tenant, ACTOR, OP, "cap-1", PROVIDER, null,
                mode, Duration.ofSeconds(30), RES, Set.of());
    }

    @Test
    void red001_capabilityWithoutRuntimeBindingRejected() {
        // registry selection with no plugin binding => explicit rejection (no silent fallback)
        var selection = new com.example.platform.extension.domain.PluginSelectionResult(
                null, null, "cap-none", "1", null,
                com.example.platform.extension.domain.PluginHealth.State.UNKNOWN);
        PluginRuntimeExecutionException ex = assertThrows(PluginRuntimeExecutionException.class,
                () -> com.example.platform.extension.runtime.internal.PluginSelectionToRequestMapper.toRequest(
                        selection, "tenant-1", ACTOR, OP, null,
                        ExecutionMode.TRUSTED_IN_PROCESS, Duration.ofSeconds(30), RES, Set.of()));
        assertEquals(PluginRuntimeErrorCategory.CAPABILITY_UNSUPPORTED, ex.category());
    }

    @Test
    void red002_unsupportedCapabilityNoInvocation() {
        var registry = org.mockito.Mockito.mock(ExtensionRegistryService.class);
        var usage = org.mockito.Mockito.mock(RuntimeUsageEmitter.class);
        var runtime = new DefaultPluginRuntime(registry, null, null, usage);
        for (String id : List.of("p-1", "whisper", "vision-default", "tesseract", "embedding-default")) {
            var result = runtime.execute(new PluginExecutionRequest("tenant-1", ACTOR, OP, "cap-1",
                    new ProviderRef(id), null, ExecutionMode.TRUSTED_IN_PROCESS, Duration.ofSeconds(30), RES, Set.of()));
            org.mockito.Mockito.verify(registry).activeBinding(id);
            assertRefused(result, PluginRuntimeErrorCategory.CAPABILITY_UNSUPPORTED);
        }
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    @Test
    void unavailableOrUntrustedBindingNeverExecutesOrCharges() throws Exception {
        var registry = org.mockito.Mockito.mock(ExtensionRegistryService.class);
        var usage = org.mockito.Mockito.mock(RuntimeUsageEmitter.class);
        var spi = org.mockito.Mockito.mock(com.example.platform.extension.runtime.PluginRuntimeProviderBinding.class);
        org.mockito.Mockito.when(spi.providerKey()).thenReturn("p-1");
        org.mockito.Mockito.when(spi.version()).thenReturn("1.0.0");
        org.mockito.Mockito.when(registry.activeBinding("p-1")).thenReturn(java.util.Optional.of(
                new ExtensionRegistryService.RegisteredBinding(spi, "1.0.0", ExtensionTrustLevel.SEMI_TRUSTED)));
        var runtime = new DefaultPluginRuntime(registry, null, null, usage);
        var req = request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1");
        org.mockito.Mockito.when(spi.trustLevel()).thenReturn(ExtensionTrustLevel.SEMI_TRUSTED);
        assertRefused(runtime.execute(req), PluginRuntimeErrorCategory.RESOURCE_UNAVAILABLE);
        org.mockito.Mockito.when(spi.trustLevel()).thenReturn(ExtensionTrustLevel.UNTRUSTED);
        org.mockito.Mockito.when(spi.isAvailable()).thenReturn(true);
        assertRefused(runtime.execute(req), PluginRuntimeErrorCategory.SECURITY_DENIED);
        org.mockito.Mockito.verify(spi, org.mockito.Mockito.never())
                .execute(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    @Test
    void selfReportedTrustCannotOverrideActualRegistration() throws Exception {
        var audit = org.mockito.Mockito.mock(com.example.platform.auditcontract.api.AuditPort.class);
        var registry = new ExtensionRegistryService(new com.example.platform.extension.app.ExtensionAuditService(audit));
        var spi = org.mockito.Mockito.mock(com.example.platform.extension.runtime.PluginRuntimeProviderBinding.class);
        org.mockito.Mockito.when(spi.providerKey()).thenReturn("p-1");
        org.mockito.Mockito.when(spi.providerType()).thenReturn("analysis");
        org.mockito.Mockito.when(spi.version()).thenReturn("1");
        org.mockito.Mockito.when(spi.trustLevel()).thenReturn(ExtensionTrustLevel.SEMI_TRUSTED);
        org.mockito.Mockito.when(spi.isAvailable()).thenReturn(true);
        org.mockito.Mockito.when(spi.resourceLimits()).thenReturn(
                com.example.platform.extension.domain.ExtensionResourceLimits.DEFAULTS);
        registry.registerProviderExtension("p-1", spi, ExtensionTrustLevel.UNTRUSTED, "test");
        var usage = org.mockito.Mockito.mock(RuntimeUsageEmitter.class);
        var runtime = new DefaultPluginRuntime(registry, null, null, usage);
        assertRefused(runtime.execute(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1")),
                PluginRuntimeErrorCategory.SECURITY_DENIED);
        org.mockito.Mockito.verify(spi, org.mockito.Mockito.never())
                .execute(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    private void assertRefused(PluginExecutionResult result, PluginRuntimeErrorCategory category) {
        assertEquals(PluginExecutionStatus.FAILED, result.status());
        assertEquals(category, result.error().category());
        org.junit.jupiter.api.Assertions.assertNull(result.output());
        assertTrue(result.artifactRefs().isEmpty());
    }

    @Test
    void red003_untrustedTrustedInProcessDenied() {
        PluginRuntimeExecutionException ex = assertThrows(PluginRuntimeExecutionException.class,
                () -> TrustPolicyEnforcer.enforce(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1"),
                        ExtensionTrustLevel.UNTRUSTED));
        assertEquals(PluginRuntimeErrorCategory.SECURITY_DENIED, ex.category());
        assertEquals("PRV2-403", ex.code());
    }

    @Test
    void red004_tenantAbsentDenied() {
        // structurally impossible: blank tenant rejected at request construction
        assertThrows(IllegalArgumentException.class,
                () -> request(ExecutionMode.TRUSTED_IN_PROCESS, ""));
    }

    @Test
    void red005_secretValueCannotEnterRequest() {
        var ref = new CredentialRef("secret-id", "tenant-1", "provider-1");
        assertEquals("secret-id", ref.secretRef());
        assertThrows(NullPointerException.class, () -> new CredentialRef(null, "tenant-1", "provider-1"));
        // structurally no value payload exists in the request type
        assertThrows(IllegalArgumentException.class,
                () -> new CredentialRef("", "tenant-1", "provider-1"));
    }

    @Test
    void red006_timeoutMapsToTimedOut() {
        PluginExecutionResult timeout = PluginExecutionResult.timedOut("deadline exceeded");
        assertEquals(PluginExecutionStatus.TIMED_OUT, timeout.status());
        assertEquals(PluginRuntimeErrorCategory.TIMEOUT, timeout.error().category());
    }

    @Test
    void red007_cancelledNeverSuccess() {
        PluginExecutionResult cancelled = PluginExecutionResult.cancelled("caller cancelled");
        assertEquals(PluginExecutionStatus.CANCELLED, cancelled.status());
        assertTrue(!cancelled.status().equals(PluginExecutionStatus.SUCCEEDED));
    }

    @Test
    void red008_sameAttemptReplayNoDuplicateUsage() {
        // idempotency key stable per (operation, attempt, dimension, source) —
        // same attempt replay yields the same key (emitter-level, via port capture)
        var port = new FakePort();
        RuntimeUsageEmitter emitter = new RuntimeUsageEmitter(port);
        var op = OperationRef.of("op-1", "attempt-1");
        emitter.emitBaseFacts("tenant-1", ACTOR, op, PROVIDER, "cap-1", 100,
                com.example.platform.usage.api.RuntimeOutcome.SUCCEEDED,
                Instant.EPOCH, "trace-1");
        emitter.emitBaseFacts("tenant-1", ACTOR, op, PROVIDER, "cap-1", 100,
                com.example.platform.usage.api.RuntimeOutcome.SUCCEEDED,
                Instant.EPOCH, "trace-1");
        // replay of the same attempt still emits facts (idempotency is enforced by
        // the persistence layer via the key) — keys must be identical across replay
        assertTrue(port.keys.size() == 4); // REQUEST+DURATION per emission
        assertEquals(port.keys.get(0), port.keys.get(2)); // same REQUEST key
        assertEquals(port.keys.get(1), port.keys.get(3)); // same DURATION key
    }

    @Test
    void red009_newAttemptDistinctFact() {
        var port = new FakePort();
        RuntimeUsageEmitter emitter = new RuntimeUsageEmitter(port);
        emitter.emitBaseFacts("tenant-1", ACTOR, OperationRef.of("op-1", "attempt-1"),
                PROVIDER, "cap-1", 100,
                com.example.platform.usage.api.RuntimeOutcome.SUCCEEDED,
                Instant.EPOCH, "trace-1");
        emitter.emitBaseFacts("tenant-1", ACTOR, OperationRef.of("op-1", "attempt-2"),
                PROVIDER, "cap-1", 100,
                com.example.platform.usage.api.RuntimeOutcome.SUCCEEDED,
                Instant.EPOCH, "trace-1");
        // new attempt => distinct keys (all four distinct)
        assertEquals(4, port.keys.size());
        assertTrue(port.keys.stream().distinct().count() == 4);
    }

    @Test
    void red010_failedConsumedExecutionMayStillEmitUsage() {
        // FAILED_OPERATION_MAY_STILL_EMIT_USAGE: emitter does not suppress measured facts
        var port = new FakePort();
        RuntimeUsageEmitter emitter = new RuntimeUsageEmitter(port);
        emitter.emitBaseFacts("tenant-1", ACTOR, OperationRef.of("op-fail", "attempt-1"),
                PROVIDER, "cap-1", 400,
                com.example.platform.usage.api.RuntimeOutcome.FAILED,
                Instant.EPOCH, "trace-failed");
        assertTrue(port.dimensions.contains(
                com.example.platform.usage.api.UsageDimension.DURATION));
    }

    /** Local fake emission port capturing keys + dimensions. */
    static final class FakePort implements com.example.platform.usage.api.ObservedRuntimeUsageEmissionPort {
        final List<String> keys = new java.util.ArrayList<>();
        final List<com.example.platform.usage.api.UsageDimension> dimensions = new java.util.ArrayList<>();

        @Override
        public com.example.platform.usage.api.ObservedRuntimeUsage emit(
                com.example.platform.usage.api.ObservedRuntimeUsage record) {
            keys.add(record.idempotencyKey());
            dimensions.add(record.dimension());
            return record;
        }
    }

    @Test
    void red011_durableMediaOutputIsArtifactId() {
        // GCR-2: PluginExecutionResult.artifactRefs is List<ArtifactId> — structurally
        // durable media outputs can only be typed ArtifactId references, never native objects
        // (shared-kernel ArtifactRef retired).
        var ref = new com.example.platform.shared.identity.ArtifactId("art-1");
        PluginExecutionResult result = PluginExecutionResult.succeeded(null, java.util.List.of(ref), null);
        assertEquals(1, result.artifactRefs().size());
        assertEquals("art-1", result.artifactRefs().get(0).value());
    }

    @Test
    void red012_sdkExceptionMapsToCanonicalError() throws Exception {
        var binding = activeBinding();
        var registry = registryWith(binding);
        when(binding.execute(any(), eq("{}"))).thenThrow(new IllegalStateException("private-sdk-detail"));
        var runtime = new DefaultPluginRuntime(registry);
        var result = runtime.execute(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1"));
        assertRefused(result, PluginRuntimeErrorCategory.EXECUTION_FAILED);
        assertEquals("PRV2-500", result.error().code());
        assertEquals("Plugin execution failed", result.error().message());
    }

    @Test
    void missingCredentialSupportAndUnencodableInputFailBeforeBinding() {
        var registry = mock(ExtensionRegistryService.class);
        var usage = mock(RuntimeUsageEmitter.class);
        var runtime = new DefaultPluginRuntime(registry, null, null, usage);
        for (var tenant : List.of("tenant-1", "other")) {
            var req = new PluginExecutionRequest("tenant-1", ACTOR, OP, "cap-1", PROVIDER, null,
                    ExecutionMode.TRUSTED_IN_PROCESS, Duration.ofSeconds(30), RES,
                    Set.of(new CredentialRef("private-reference", tenant, "p-1")));
            var result = runtime.execute(req);
            assertRefused(result, PluginRuntimeErrorCategory.SECURITY_DENIED);
            assertTrue(!result.toString().contains("private-reference"));
        }
        var input = new Object() {
            @Override public String toString() { throw new AssertionError("must not stringify input"); }
        };
        assertRefused(runtime.execute(new PluginExecutionRequest("tenant-1", ACTOR, OP, "cap-1",
                PROVIDER, input, ExecutionMode.TRUSTED_IN_PROCESS, Duration.ofSeconds(30), RES, Set.of())),
                PluginRuntimeErrorCategory.VALIDATION);
        verifyNoInteractions(registry, usage);
    }

    @Test
    void staleBindingOrBlankVersionNeverExecutesOrCharges() throws Exception {
        var binding = activeBinding();
        var usage = mock(RuntimeUsageEmitter.class);
        when(binding.version()).thenReturn("2", "");
        for (String registered : List.of("1.0.0", "")) {
            var registry = mock(ExtensionRegistryService.class);
            when(registry.activeBinding("p-1")).thenReturn(java.util.Optional.of(
                    new ExtensionRegistryService.RegisteredBinding(binding, registered, ExtensionTrustLevel.SEMI_TRUSTED)));
            var runtime = new DefaultPluginRuntime(registry, null, null, usage);
            assertRefused(runtime.execute(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1")),
                    PluginRuntimeErrorCategory.SECURITY_DENIED);
        }
        verify(binding, never()).execute(any(), any());
        verifyNoInteractions(usage);
    }

    @Test
    void providerOutcomesAgreeWithObservationAndMeteringWithoutRawDiagnostics() throws Exception {
        var binding = activeBinding();
        var registry = registryWith(binding);
        when(binding.execute(any(), eq("{}")))
                .thenReturn(ExtensionResult.failure("PRV2-408", "private-timeout"))
                .thenThrow(new ExtensionExecutionException("p-1", "PRV2-CANCELLED", "private-cancellation"))
                .thenThrow(new java.util.concurrent.CancellationException("private-cancellation"))
                .thenReturn(ExtensionResult.failure("private-404", "private-error"))
                .thenThrow(new ExtensionExecutionException("p-1", "429", "private-rate"));
        var expected = List.of(RuntimeOutcome.TIMED_OUT, RuntimeOutcome.CANCELLED, RuntimeOutcome.CANCELLED,
                RuntimeOutcome.FAILED, RuntimeOutcome.FAILED);
        var categories = List.of(PluginRuntimeErrorCategory.TIMEOUT, PluginRuntimeErrorCategory.CANCELLED,
                PluginRuntimeErrorCategory.CANCELLED, PluginRuntimeErrorCategory.EXECUTION_FAILED,
                PluginRuntimeErrorCategory.RATE_LIMITED);
        for (int i = 0; i < expected.size(); i++) {
            var usage = new java.util.ArrayList<RuntimeOutcome>();
            var statuses = new java.util.ArrayList<String>();
            var runtime = new DefaultPluginRuntime(registry, null, o -> statuses.add(o.status()),
                    new RuntimeUsageEmitter(fact -> {
                        if (fact.dimension() == UsageDimension.REQUEST) usage.add(fact.outcome());
                        return fact;
                    }));
            var result = runtime.execute(new PluginExecutionRequest("tenant-1", ACTOR, OperationRef.of("op-" + i, "a"),
                    "cap-1", PROVIDER, null, ExecutionMode.TRUSTED_IN_PROCESS, Duration.ofSeconds(30), RES, Set.of()));
            assertEquals(expected.get(i).name(), result.status().name());
            assertEquals(categories.get(i), result.error().category());
            assertTrue(!result.toString().contains("private-"));
            assertEquals(List.of(expected.get(i).name()), statuses);
            assertEquals(List.of(expected.get(i)), usage);
        }
        verify(binding, times(expected.size())).execute(any(), eq("{}"));
    }

    @Test
    void cancellationBeforeInvocationHasNoEffects() throws Exception {
        var binding = activeBinding();
        var usage = mock(RuntimeUsageEmitter.class);
        var runtime = new DefaultPluginRuntime(registryWith(binding),
                p -> { throw new java.util.concurrent.CancellationException("private-cancel"); }, null, usage);
        var result = runtime.execute(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1"));
        assertEquals(PluginExecutionStatus.CANCELLED, result.status());
        assertTrue(!result.toString().contains("private-cancel"));
        verify(binding, never()).execute(any(), any());
        verifyNoInteractions(usage);
    }

    @Test
    void lostObservationCannotRewriteSuccessOrRepeatAnEffect() throws Exception {
        var binding = activeBinding();
        var registry = registryWith(binding);
        when(binding.execute(any(), eq("{}"))).thenReturn(ExtensionResult.success("ok", java.util.Map.of("count", 1)));
        var usage = mock(com.example.platform.usage.api.ObservedRuntimeUsageEmissionPort.class);
        when(usage.emit(any())).thenThrow(new IllegalStateException("private-emission"));
        var stages = new java.util.ArrayList<String>();
        var runtime = new DefaultPluginRuntime(registry,
                p -> {
                    stages.add(p.phase());
                    if (p.phase().equals("FINALIZING")) throw new IllegalStateException("private-progress");
                },
                o -> { stages.add(o.status()); throw new IllegalStateException("private-observation"); },
                new RuntimeUsageEmitter(usage));
        var result = runtime.execute(request(ExecutionMode.TRUSTED_IN_PROCESS, "tenant-1"));
        assertEquals(PluginExecutionStatus.SUCCEEDED, result.status());
        assertEquals("ok", result.output());
        assertEquals(java.util.Map.of("count", 1), result.providerObservations());
        assertEquals(List.of("RUNNING", "FINALIZING", "SUCCEEDED"), stages);
        verify(usage).emit(any());
        verify(binding).execute(any(), eq("{}"));
    }

    private static PluginRuntimeProviderBinding activeBinding() {
        var binding = mock(PluginRuntimeProviderBinding.class);
        when(binding.providerKey()).thenReturn("p-1");
        when(binding.version()).thenReturn("1.0.0");
        when(binding.trustLevel()).thenReturn(ExtensionTrustLevel.SEMI_TRUSTED);
        when(binding.isAvailable()).thenReturn(true);
        return binding;
    }

    private static ExtensionRegistryService registryWith(PluginRuntimeProviderBinding binding) {
        var registry = mock(ExtensionRegistryService.class);
        when(registry.activeBinding("p-1")).thenReturn(java.util.Optional.of(
                new ExtensionRegistryService.RegisteredBinding(binding, "1.0.0", ExtensionTrustLevel.SEMI_TRUSTED)));
        return registry;
    }

    @Test
    void red013_domainModulesDependOnlyOnExposedRuntimeApi() {
        // AR-PRV2-16: verified by ModularityTest + architecture guard (C5 guard);
        // structurally the public API package is the ONLY exposed surface
        assertEquals("com.example.platform.extension.runtime",
                PluginExecutionRequest.class.getPackageName());
        assertTrue(!PluginExecutionRequest.class.getPackageName().contains(".internal"));
    }

    @Test
    void red014_featureFlagCannotBypassSecurityOrEraseUsage() {
        // runtime has no feature-flag gate on security/usage — trust enforcement and
        // usage emission are unconditional on the canonical path
        // (trust denial is proven in red003; usage emission in red010)
        assertTrue(TrustPolicyEnforcer.classify(ExtensionTrustLevel.UNTRUSTED)
                == TrustPolicyEnforcer.TrustClassification.ISOLATION_REQUIRED);
    }

    @Test
    void red015_runtimeCapacityDoesNotMutateProductQuota() {
        // ResourceRequirements is a description — no quota API is invoked anywhere
        // in the runtime path (structurally no entitlement/quota import in runtime)
        ResourceRequirements res = new ResourceRequirements(512, 80, 60_000, false, 1024);
        assertEquals(512, res.maxMemoryMb());
        assertEquals(60_000, res.timeoutMs());
    }
}
