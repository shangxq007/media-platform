package com.example.platform.extension.runtime;

import com.example.platform.usage.api.*;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;

public final class PluginUsage {
    private PluginUsage() {}
    public static void verify(ApplicationContext context, ObservedRuntimeUsageEmissionPort emission) {
        Object runtime = AopTestUtils.getUltimateTargetObject(context.getBean(PluginRuntime.class));
        Object runtimeEmitter = ReflectionTestUtils.getField(runtime, "usageEmitter");
        assertNotNull(runtimeEmitter, "Production PluginRuntime must emit through the canonical usage port");
        assertSame(emission, ReflectionTestUtils.getField(runtimeEmitter, "emissionPort"));
    }
    public static void emit(ApplicationContext context) {
        Object runtime = AopTestUtils.getUltimateTargetObject(context.getBean(PluginRuntime.class));
        var runtimeEmitter = (com.example.platform.extension.runtime.internal.RuntimeUsageEmitter)
                ReflectionTestUtils.getField(runtime, "usageEmitter");
        assertNotNull(runtimeEmitter);
        runtimeEmitter.emitBaseFacts("ep32-runtime-tenant", new CanonicalActorRef("ep32-user", "USER"),
                OperationRef.of("ep32-operation", "ep32-attempt"), new ProviderRef("ep32-provider"),
                "ep32-capability", 12, RuntimeOutcome.SUCCEEDED, Instant.parse("2026-09-12T00:00:00Z"), "ep32-trace");
    }
}
