package com.example.platform.extension.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.extension.api.port.PluginSelectionPolicy;
import com.example.platform.extension.domain.CapabilityDescriptor;
import com.example.platform.extension.domain.HandledObjectDescriptor;
import com.example.platform.extension.domain.InvocationContract;
import com.example.platform.extension.domain.OperationRequest;
import com.example.platform.extension.domain.PermissionDescriptor;
import com.example.platform.extension.domain.PluginDescriptor;
import com.example.platform.extension.domain.PluginDescriptorFixtures;
import com.example.platform.extension.domain.PluginGuarantee;
import com.example.platform.extension.domain.PluginHealth;
import com.example.platform.extension.domain.PluginRuntimeRequirement;
import com.example.platform.extension.domain.ResourceRequirement;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * GREEN: deterministic matching (frozen contract A092). Reconciled from the
 * authentic RED proof (PluginSelectionRedTest): the baseline had no
 * deterministic matcher; these assertions prove capability match, handled
 * object match, API compatibility, health eligibility and selection now exist.
 */
class PluginMatcherTest {

    private PluginRegistryImpl registry;
    private PluginHealthRegistry healthRegistry;
    private PluginMatcher matcher;

    @BeforeEach
    void setUp() {
        healthRegistry = new PluginHealthRegistry();
        registry = new PluginRegistryImpl(new PluginDescriptorValidator(), healthRegistry);
        matcher = new PluginMatcher(registry, healthRegistry, new PluginDefaultSelectionPolicy());
    }

    private static PluginDescriptor plugin(String id, String capabilityId) {
        return new PluginDescriptor(
                id, "1.0.0", "1", "media-platform",
                List.of(new CapabilityDescriptor(
                        capabilityId, "1.0", "render", "RenderExecutionPlan",
                        "ArtifactReference", CapabilityDescriptor.InvocationMode.SYNC_ONLY)),
                List.of(new HandledObjectDescriptor(
                        "RenderExecutionPlan", "1",
                        "com.example.platform.render.domain.compile.executionplan.RenderExecutionPlan",
                        List.of("profile", "timelineSnapshotId"), List.of(),
                        HandledObjectDescriptor.TenantBehavior.TENANT_SCOPED)),
                InvocationContract.syncOnlyDefault(),
                List.of(new PermissionDescriptor("media.execute")),
                PluginDescriptorFixtures.resourceRequirements(),
                PluginRuntimeRequirement.trustedInProcess(),
                PluginDescriptorFixtures.guarantees());
    }

    @Test
    void capabilityMatch() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        var results = matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan"));
        assertEquals(1, results.size());
        assertEquals("media.render.ffmpeg", results.get(0).pluginId());
    }

    @Test
    void capabilityVersionMatch() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan"))
                .stream().noneMatch(r -> !r.capabilityContractVersion().equals("1.0")));
        // Version mismatch -> no match.
        assertTrue(matcher.match(OperationRequest.of("media.render", "2", "RenderExecutionPlan")).isEmpty());
    }

    @Test
    void handledObjectMatch() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).size() == 1);
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "SomeOtherObject")).isEmpty());
    }

    @Test
    void platformApiCompatibility() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).size() == 1);
    }

    @Test
    void healthEligibilityUnknownHealthyDegradedEligible() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        healthRegistry.record("media.render.ffmpeg", PluginHealth.State.UNKNOWN);
        assertEquals(1, matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).size());
        healthRegistry.record("media.render.ffmpeg", PluginHealth.State.HEALTHY);
        assertEquals(1, matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).size());
        healthRegistry.record("media.render.ffmpeg", PluginHealth.State.DEGRADED);
        assertEquals(1, matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).size());
    }

    @Test
    void healthEligibilityUnhealthyDisabledIneligible() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        healthRegistry.record("media.render.ffmpeg", PluginHealth.State.UNHEALTHY);
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).isEmpty());
        healthRegistry.record("media.render.ffmpeg", PluginHealth.State.DISABLED);
        assertTrue(matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan")).isEmpty());
    }

    @Test
    void explicitSelection() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        registry.register(plugin("media.render.second", "media.render"));
        OperationRequest request = new OperationRequest(
                "media.render", "1.0", "RenderExecutionPlan", null,
                new OperationRequest.SelectionPolicyContext("media.render.ffmpeg", "1.0.0"));
        var selected = matcher.select(request);
        assertEquals("media.render.ffmpeg", selected.pluginId());
    }

    @Test
    void policyPrioritySelection() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        registry.register(plugin("media.render.second", "media.render"));
        // Policy priority: second plugin higher priority.
        PluginSelectionPolicy policy = d -> d.pluginId().equals("media.render.second") ? 10 : 0;
        PluginMatcher prioritized = new PluginMatcher(registry, healthRegistry, policy);
        OperationRequest request = new OperationRequest(
                "media.render", "1.0", "RenderExecutionPlan", null, null);
        var selected = prioritized.select(request);
        assertEquals("media.render.second", selected.pluginId());
    }

    @Test
    void scoreBelongsToTheEnumeratedDescriptorEvenWhenTheIdIsReused() {
        var first = plugin("media.render.first", "media.render");
        var second = plugin("media.render.second", "media.render");
        var registration = registry.registerRuntime(first);
        registry.registerRuntime(second);
        var scores = new java.util.ArrayList<PluginDescriptor>();
        var ranked = new PluginMatcher(registry, healthRegistry, descriptor -> {
            scores.add(descriptor);
            if (descriptor == first) {
                registration.close();
                registry.registerRuntime(plugin(first.pluginId(), "media.other"));
                return 3;
            }
            return 1;
        });
        var request = OperationRequest.of("media.render", "1.0", "RenderExecutionPlan");
        var initial = ranked.match(request);
        assertEquals(first.pluginId(), initial.get(0).pluginId());
        assertEquals(List.of(first, second), scores);
        assertThrows(UnsupportedOperationException.class, initial::clear);
        scores.clear();
        assertEquals(second.pluginId(), ranked.select(request).pluginId());
        assertEquals(List.of(second), scores);
    }

    @Test
    void tenantDenialPrecedesExplicitSelectionAndScoring() {
        var plugin = plugin("media.render.first", "media.render");
        registry.registerRuntime(plugin);
        var restricted = new PluginMatcher(registry, healthRegistry,
                ignored -> { throw new AssertionError("denied candidate reached scoring"); },
                (id, tenant) -> !"denied".equals(tenant));
        var request = new OperationRequest("media.render", "1.0", "RenderExecutionPlan",
                new OperationRequest.TenantEnablementContext("denied", true),
                new OperationRequest.SelectionPolicyContext(plugin.pluginId(), plugin.pluginVersion()));
        assertTrue(restricted.match(request).isEmpty());
        assertTrue(assertThrows(IllegalStateException.class, () -> restricted.select(request))
                .getMessage().startsWith(PluginMatcher.MTC_NO_MATCH));
    }

    @Test
    void noMatchOutcome() {
        registry.register(plugin("media.render.ffmpeg", "media.render"));
        var results = matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan"));
        assertEquals(1, results.size());
        var empty = matcher.match(OperationRequest.of("missing.capability", "1.0", "RenderExecutionPlan"));
        assertTrue(empty.isEmpty());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> matcher.select(OperationRequest.of("missing.capability", "1.0", "RenderExecutionPlan")));
        assertTrue(ex.getMessage().startsWith(PluginMatcher.MTC_NO_MATCH));
    }

    @Test
    void deterministicMatchingStableOrdering() {
        registry.register(plugin("media.render.zzz", "media.render"));
        registry.register(plugin("media.render.aaa", "media.render"));
        var first = matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan"));
        var second = matcher.match(OperationRequest.of("media.render", "1.0", "RenderExecutionPlan"));
        assertEquals(first, second);
        // Stable identity ordering in candidate presentation.
        assertEquals("media.render.aaa", first.get(0).pluginId());
    }
}
