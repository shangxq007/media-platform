package com.example.platform.extension.runtime.internal;

import com.example.platform.extension.app.ExtensionRegistryService;
import com.example.platform.extension.domain.ExtensionContext;
import com.example.platform.extension.domain.ExtensionExecutionException;
import com.example.platform.extension.domain.ExtensionResult;
import com.example.platform.extension.runtime.ExecutionMode;
import com.example.platform.extension.runtime.PluginExecutionProgress;
import com.example.platform.extension.runtime.PluginExecutionRequest;
import com.example.platform.extension.runtime.PluginExecutionResult;
import com.example.platform.extension.runtime.PluginRuntime;
import com.example.platform.extension.runtime.PluginRuntimeErrorCategory;
import com.example.platform.extension.runtime.PluginRuntimeExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.example.platform.usage.api.RuntimeOutcome;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Default Plugin Runtime V2 execution authority (PRV2-ADR-001/003).
 *
 * <p>Execution flow: validate invariants → trust enforcement (GAP-003) →
 * resolve canonical provider binding via ExtensionRegistryService →
 * execute → map timeout/cancel/progress → observability.</p>
 *
 * <p>The runtime does NOT own retry (PLUGIN_RUNTIME_RETRY_OWNERSHIP_V1, PLUGIN_RUNTIME_SINGLE_ATTEMPT_V1)
 * and does NOT mutate domain lifecycle state (AR-PRV2-02, AR-PRV2-14).
 * PMPR-S1: SPI compatibility adapter removed — binding is direct.</p>
 */
public final class DefaultPluginRuntime implements PluginRuntime {

    private static final Logger log = LoggerFactory.getLogger(DefaultPluginRuntime.class);

    private final ExtensionRegistryService registry;
    private final Consumer<PluginExecutionProgress> progressListener;
    private final Consumer<PluginRuntimeObservation> observationSink;
    private final RuntimeUsageEmitter usageEmitter;

    public DefaultPluginRuntime(ExtensionRegistryService registry) {
        this(registry, null, null, null);
    }

    public DefaultPluginRuntime(ExtensionRegistryService registry,
                                Consumer<PluginExecutionProgress> progressListener,
                                Consumer<PluginRuntimeObservation> observationSink,
                                RuntimeUsageEmitter usageEmitter) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.progressListener = progressListener;
        this.observationSink = observationSink;
        this.usageEmitter = usageEmitter;
    }

    @Override
    public PluginExecutionResult execute(PluginExecutionRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        long started = System.nanoTime();
        PluginExecutionResult result;
        try {
            result = executeOnce(request, started);
        } catch (CancellationException cancelled) {
            result = PluginExecutionResult.cancelled("Plugin execution cancelled");
        } catch (RuntimeException failure) {
            result = executionFailed();
        }
        if (observationSink != null) {
            try {
                record(request, result, started);
            } catch (RuntimeException failure) {
                log.warn("Plugin observation could not be recorded");
            }
        }
        return result;
    }

    private PluginExecutionResult executeOnce(PluginExecutionRequest request, long started) {
        // This binding has no credential store or typed input codec. Never ignore a
        // credential requirement or convert an arbitrary payload with toString().
        if (!request.secretRefs().isEmpty()) {
            return denied();
        }
        if (request.input() != null) {
            return PluginExecutionResult.failed(PluginRuntimeErrorCategory.VALIDATION,
                    "PRV2-400", "Unsupported plugin input");
        }
        var snapshot = registry.activeBinding(request.providerRef().providerId()).orElse(null);
        if (snapshot == null) {
            return unsupported();
        }
        var binding = snapshot.instance();
        var trust = snapshot.trust();
        if (request.executionMode() != ExecutionMode.TRUSTED_IN_PROCESS
                || trust == null || trust != binding.trustLevel()
                || !request.providerRef().providerId().equals(binding.providerKey())
                || snapshot.version() == null || snapshot.version().isBlank()
                || !snapshot.version().equals(binding.version())) {
            return denied();
        }
        try {
            TrustPolicyEnforcer.enforce(request, trust);
        } catch (PluginRuntimeExecutionException refusal) {
            return denied();
        }
        if (!binding.isAvailable()) {
            return unavailable();
        }

        if (progressListener != null) {
            progressListener.accept(new PluginExecutionProgress("RUNNING", 0, 0, null, Instant.now()));
        }
        var result = executeViaBinding(request, snapshot);
        emitObservedUsage(request, result, started);
        if (progressListener != null) {
            try {
                progressListener.accept(new PluginExecutionProgress("FINALIZING", 1, 1, null, Instant.now()));
            } catch (RuntimeException failure) {
                log.warn("Plugin progress could not be recorded");
            }
        }
        return result;
    }

    private void emitObservedUsage(
            PluginExecutionRequest request, PluginExecutionResult result, long startedNanos) {
        if (usageEmitter == null) {
            return;
        }
        if (result.error() != null && switch (result.error().category()) {
            case VALIDATION, CAPABILITY_UNSUPPORTED, SECURITY_DENIED, RESOURCE_UNAVAILABLE -> true;
            default -> false;
        }) {
            return;
        }
        long durationMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000);
        RuntimeOutcome outcome = switch (result.status()) {
            case SUCCEEDED -> RuntimeOutcome.SUCCEEDED;
            case FAILED -> RuntimeOutcome.FAILED;
            case TIMED_OUT -> RuntimeOutcome.TIMED_OUT;
            case CANCELLED -> RuntimeOutcome.CANCELLED;
        };
        Instant occurredAt = Instant.now();
        try {
            usageEmitter.emitBaseFacts(
                    request.tenantId(), request.actorRef(), request.operationRef(),
                    request.providerRef(), request.capability(), durationMs, outcome,
                    occurredAt, "prv2-" + request.operationRef().operationId());
        } catch (RuntimeException emissionFailure) {
            // A lost acknowledgement cannot authorize another provider attempt.
            log.warn("Plugin usage persistence unconfirmed");
        }
    }

    private PluginExecutionResult executeViaBinding(PluginExecutionRequest request,
            ExtensionRegistryService.RegisteredBinding snapshot) {
        var binding = snapshot.instance();
        String providerId = request.providerRef().providerId();
        ExtensionContext context = ExtensionContext.builder()
                .extensionKey(providerId)
                .extensionVersion(snapshot.version())
                .tenantId(request.tenantId())
                .userId(request.actorRef().actorId())
                .traceId("prv2-" + request.operationRef().operationId())
                .trustLevel(snapshot.trust())
                .build();
        try {
            ExtensionResult result = binding.execute(context, "{}");
            if (result == null) return executionFailed();
            if (!result.success()) return providerFailure(result.errorCode());
            return PluginExecutionResult.succeeded(result.outputJson(), java.util.List.of(),
                    result.metrics().isEmpty() ? null : result.metrics());
        } catch (ExtensionExecutionException failure) {
            return providerFailure(failure.getErrorCode());
        } catch (CancellationException cancelled) {
            return PluginExecutionResult.cancelled("Plugin execution cancelled");
        } catch (RuntimeException failure) {
            return executionFailed();
        }
    }

    private void record(PluginExecutionRequest request, PluginExecutionResult result, long startedNanos) {
        long latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;
        observationSink.accept(new PluginRuntimeObservation(
                request.operationRef().operationId(),
                request.operationRef().attemptId(),
                request.providerRef().providerId(),
                request.capability(),
                request.executionMode().name(),
                latencyMs,
                result.status().name(),
                result.error() != null ? result.error().category().name() : null,
                result.error() != null ? result.error().providerOperationId() : null,
                null,
                null,
                null,
                Instant.now()));
    }

    // Use only known codes. Provider text may carry credentials, paths or other private data.
    private static PluginExecutionResult providerFailure(String code) {
        return switch (code == null ? "" : code) {
            case "404", "PRV2-404" -> unsupported();
            case "408", "PRV2-408", "TIMEOUT", "TIMED_OUT", "PRV2-TIMEOUT" ->
                    PluginExecutionResult.timedOut("Plugin execution timed out");
            case "CANCELLED", "PRV2-CANCELLED" ->
                    PluginExecutionResult.cancelled("Plugin execution cancelled");
            case "429", "PRV2-429", "RATE_LIMITED" ->
                    PluginExecutionResult.failed(PluginRuntimeErrorCategory.RATE_LIMITED,
                            "PRV2-429", "Plugin rate limit reached");
            case "RESOURCE_UNAVAILABLE", "RESOURCE_LIMIT_EXCEEDED", "PRV2-503" -> unavailable();
            default -> executionFailed();
        };
    }

    private static PluginExecutionResult denied() {
        return PluginExecutionResult.failed(PluginRuntimeErrorCategory.SECURITY_DENIED,
                "PRV2-403", "Plugin execution denied");
    }

    private static PluginExecutionResult unsupported() {
        return PluginExecutionResult.failed(PluginRuntimeErrorCategory.CAPABILITY_UNSUPPORTED,
                "PRV2-404", "No executable provider binding");
    }

    private static PluginExecutionResult unavailable() {
        return PluginExecutionResult.failed(PluginRuntimeErrorCategory.RESOURCE_UNAVAILABLE,
                "PRV2-503", "Provider unavailable");
    }

    private static PluginExecutionResult executionFailed() {
        return PluginExecutionResult.failed(PluginRuntimeErrorCategory.EXECUTION_FAILED,
                "PRV2-500", "Plugin execution failed");
    }
}
