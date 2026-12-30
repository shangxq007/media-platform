package com.example.platform.composition;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.composition.app.*;
import com.example.platform.composition.domain.CompositionModels.*;
import com.example.platform.execution.admission.ProviderBoundExecutionPlan;
import com.example.platform.extension.app.PluginDescriptorValidator;
import com.example.platform.extension.app.PluginHealthRegistry;
import com.example.platform.extension.app.PluginRegistryImpl;
import com.example.platform.extension.domain.PluginHealth;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class CompositionProviderBoundExecutionPlanAdapterTest {
    private static final CompositionProviderBoundCapabilityAuthority AUTHORITY = new Authority();
    private static final CompositionPublishedRevisionAuthority REVISIONS = (tenant, workspace, id, version) -> Optional.of(published(workflow(Lifecycle.PUBLISHED)));
    private static final CompositionResourceResolver RESOURCES = (workflow, tenant, workspace) -> new CompositionResourceResolver.ResourceResolution(Set.of());
    private static final CompositionEntitlementQuotaResolver QUOTA = (workflow, tenant, workspace, actor) -> new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("ent-1", Map.of("compose", "granted"), BigDecimal.ONE, BigDecimal.valueOf(3));

    @Test
    void lowersPublishedWorkflowWithTypedProviderBindingAndIo() {
        var plan = lower(workflow(Lifecycle.PUBLISHED), AUTHORITY);

        assertEquals("1.0", plan.publishedRevision().version());
        assertEquals(1, plan.publishedRevision().revision());
        assertEquals("provider.test", plan.capabilityBindings().getFirst().providerIdentity().registryReference());
        assertEquals("Artifact", plan.outputs().getFirst().contract());
        assertEquals(ProviderBoundExecutionPlan.ExecutionMode.ASYNCHRONOUS, plan.executionMode());
    }

    @Test
    void cannotSubstituteRemainingBalanceForThePublishedCharge() {
        CompositionEntitlementQuotaResolver mismatch = (w,t,s,a) ->
                new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("ent-1", Map.of("compose", "granted"),
                        BigDecimal.valueOf(3));
        assertThrows(IllegalArgumentException.class, () -> CompositionProviderBoundExecutionPlanAdapter.lower(
                REVISIONS, AUTHORITY, RESOURCES, mismatch,
                new ProviderBoundExecutionPlan.Scope("tenant", "workspace", "actor"), "composition", "1.0",
                "key", "hash", "cancel", "retry"));
    }

    @Test
    void rejectsUnpublishedRevision() {
        assertThrows(IllegalArgumentException.class, () -> lower(workflow(Lifecycle.DRAFT)));
    }

    @Test
    void rejectsScopeMismatchAndMissingProviderBinding() {
        assertThrows(IllegalArgumentException.class, () ->
                CompositionProviderBoundExecutionPlanAdapter.lower(REVISIONS, AUTHORITY, RESOURCES, QUOTA,
                        new ProviderBoundExecutionPlan.Scope("other", "workspace", "actor"), "composition", "1.0",
                        "key", "hash", "cancel", "retry"));
        var missing = new Authority(true);
        assertThrows(IllegalArgumentException.class, () -> lower(workflow(Lifecycle.PUBLISHED), missing));
    }

    private static ProviderBoundExecutionPlan lower(TemplateWorkflow workflow) {
        return lower(workflow, AUTHORITY);
    }
    private static ProviderBoundExecutionPlan lower(TemplateWorkflow workflow,
            CompositionProviderBoundCapabilityAuthority authority) {
        CompositionPublishedRevisionAuthority revisions = (tenant, workspace, id, version) -> Optional.of(published(workflow));
        return CompositionProviderBoundExecutionPlanAdapter.lower(revisions, authority, RESOURCES, QUOTA,
                new ProviderBoundExecutionPlan.Scope("tenant", "workspace", "actor"), "composition", "1.0",
                "key", "hash", "cancel", "retry");
    }
    private static CompositionPublishedRevisionAuthority.PublishedRevision published(TemplateWorkflow workflow) {
        return new CompositionPublishedRevisionAuthority.PublishedRevision(workflow, "fp-1");
    }
    private static TemplateWorkflow workflow(Lifecycle lifecycle) {
        return new TemplateWorkflow("composition", "1.0", "Composition",
                List.of(new WorkflowStep("source", "media.thumbnail", "1.0", Map.of(), Set.of(), Set.of())),
                List.of(), List.of(), Set.of("media.thumbnail"), Set.of(ExecutionMode.ASYNCHRONOUS), Set.of(),
                List.of(new WorkflowOutput("result", "Artifact", "source", "output")),
                new WorkflowEntry("input", new ContractRef("Artifact", "1"), "source", "input"),
                new CostEstimate(BigDecimal.ONE, "quota", BigDecimal.ONE), new Reliability(true, true, 1),
                lifecycle, "tenant", "workspace", 1);
    }

    private static final class Authority implements CompositionProviderBoundCapabilityAuthority {
        private final boolean missing;
        private Authority() { this(false); }
        private Authority(boolean missing) { this.missing = missing; }
        @Override public List<CapabilityAvailability> publicAvailability() {
            return List.of(new CapabilityAvailability("media.thumbnail", "1.0",
                    new ContractRef("Artifact", "1"), new ContractRef("Artifact", "1"), Set.of(), Set.of(),
                    Set.of(ExecutionMode.ASYNCHRONOUS), Availability.AVAILABLE, "test",
                    new CostEstimate(BigDecimal.ONE, "quota", BigDecimal.ONE), new Reliability(true, true, 1), Set.of(), Set.of()));
        }
        @Override public Optional<CapabilityAvailability> resolve(String id, String version) {
            return publicAvailability().stream().filter(x -> x.capabilityId().equals(id) && x.version().equals(version)).findFirst();
        }
        @Override public Optional<ProviderBoundCapability> resolveProviderBound(String id, String version) {
            if (missing) return Optional.empty();
            return Optional.of(new ProviderBoundCapability(id, version, "provider.test", "contract-1",
                    "Artifact", "1", "Artifact", "1"));
        }
    }

    @Test
    void bindsOnceEvenIfRegistrationDisappearsBeforeOutputConstruction() {
        var authority = org.mockito.Mockito.spy(new Authority());
        var first = AUTHORITY.resolveProviderBound("media.thumbnail", "1.0");
        org.mockito.Mockito.doReturn(first, Optional.empty()).when(authority)
                .resolveProviderBound("media.thumbnail", "1.0");
        var plan = lower(workflow(Lifecycle.PUBLISHED), authority);
        assertEquals("1", plan.outputs().getFirst().contractVersion());
        org.mockito.Mockito.verify(authority).resolveProviderBound("media.thumbnail", "1.0");
    }

    @Test
    void bothHealthyOnlyCompatibleOutputIsPinnedWhenRegisteredLast() {
        assertHealthyBinding(false);
    }

    @Test
    void bothHealthyOnlyCompatibleOutputIsPinnedWhenRegisteredFirst() {
        assertHealthyBinding(true);
    }

    private static void assertHealthyBinding(boolean compatibleFirst) {
        var health = new PluginHealthRegistry();
        var registry = new PluginRegistryImpl(new PluginDescriptorValidator(), health);
        var catalog = new RegistryAvailabilityProjection(com.example.platform.extension.api.port.PluginRegistries.lookup(registry, registry));
        var workflow = workflow(Lifecycle.PUBLISHED);
        var order = compatibleFirst ? List.of("media.beta", "media.alpha") : List.of("media.alpha", "media.beta");
        var handles = new HashMap<String, com.example.platform.extension.api.port.PluginRegistrationPort.Registration>();
        for (var id : order) {
            handles.put(id, CompositionCapabilityCatalogCoverImageTest.registerProvider(
                    registry, id, "media.thumbnail", "Artifact",
                    id.equals("media.beta") ? "Artifact" : "ProviderExecutionOutput"));
            health.record(id, PluginHealth.State.HEALTHY);
        }
        assertEquals(PluginHealth.State.HEALTHY, registry.healthOf("media.alpha").state());
        assertEquals(PluginHealth.State.HEALTHY, registry.healthOf("media.beta").state());
        var plan = lower(workflow, catalog);
        assertEquals(1, plan.capabilityBindings().size());
        var pin = plan.capabilityBindings().getFirst();
        assertEquals("media.beta@1.0.0", pin.providerIdentity().registryReference());
        assertEquals("1.0", pin.capabilityVersion());

        health.record("media.beta", PluginHealth.State.DISABLED);
        assertTrue(catalog.resolveProviderBound("media.thumbnail", "1.0").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> lower(workflow, catalog));
        health.record("media.beta", PluginHealth.State.HEALTHY);
        assertEquals(pin, lower(workflow, catalog).capabilityBindings().getFirst());
        handles.get("media.beta").close();
        assertEquals(PluginHealth.State.UNKNOWN, registry.healthOf("media.beta").state());
        assertEquals(PluginHealth.State.HEALTHY, registry.healthOf("media.alpha").state());
        assertTrue(catalog.resolveProviderBound("media.thumbnail", "1.0").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> lower(workflow, catalog));
        assertEquals("media.beta@1.0.0", plan.capabilityBindings().getFirst().providerIdentity().registryReference());
    }

    @Test
    void realCatalogPinsSupportedRangeAndRejectsOtherVersions() {
        var fixture = CompositionCapabilityCatalogCoverImageTest.composition();
        CompositionCapabilityCatalogCoverImageTest.registerProvider(fixture.registry(),
                "media.thumb", "media.thumbnail", "Artifact", "Artifact");
        var w = workflow(Lifecycle.PUBLISHED);
        var ranged = new TemplateWorkflow(w.id(), w.version(), w.name(),
                List.of(new WorkflowStep("source", "media.thumbnail", ">=1.0", Map.of(), Set.of(), Set.of())),
                w.bindings(), w.parameters(), w.requiredCapabilities(), w.executionModes(), w.requiredAssets(),
                w.entitlements(), w.outputs(), w.entry(), w.estimate(), w.reliability(),
                w.lifecycle(), w.tenantId(), w.workspaceId(), w.revision());
        var plan = lower(ranged, fixture.projection());
        var pin = plan.capabilityBindings().getFirst();
        assertEquals("1.0", pin.capabilityVersion());
        assertEquals("media.thumb@1.0.0", pin.providerIdentity().registryReference());
        assertEquals("1.0", fixture.projection().resolveProviderBound("media.thumbnail", ">=1.0")
                .orElseThrow().capabilityVersion());
        assertTrue(fixture.projection().resolveProviderBound("media.thumbnail", ">=2.0").isEmpty());
    }

    @Test
    void savedWorkflowCannotLoseItsGrantRequirementOrPublishWithoutIt() {
        var w = workflow(Lifecycle.DRAFT);
        var required = Set.of(new EntitlementRequirement("video.edit", "2"));
        var draft = new TemplateWorkflow(w.id(), w.version(), w.name(), w.steps(), w.bindings(),
                w.parameters(), w.requiredCapabilities(), w.executionModes(), w.requiredAssets(),
                required, w.outputs(), w.entry(), w.estimate(), w.reliability(),
                w.lifecycle(), w.tenantId(), w.workspaceId(), w.revision());
        var access = org.mockito.Mockito.mock(CompositionAccess.class);
        org.mockito.Mockito.when(access.resolve("workspace"))
                .thenReturn(new CompositionAccess.Scope("tenant","workspace","actor"));
        var repository = org.mockito.Mockito.mock(CompositionRepository.class);
        var resources = org.mockito.Mockito.mock(CompositionResourceAuthority.class);
        var service = new CompositionService(AUTHORITY, repository, access, resources);
        var saved = service.saveWorkflow(draft, "other");
        assertEquals(required, saved.entitlements());
        assertEquals(w.revision() + 1, saved.revision());
        org.mockito.Mockito.when(repository.draft(CompositionRepository.Kind.WORKFLOW, "tenant", "workspace", w.id(),
                TemplateWorkflow.class)).thenReturn(Optional.of(saved));
        org.mockito.Mockito.when(resources.resolve("tenant", "workspace", "actor", w.id(), Set.of(),
                Set.of(), BigDecimal.ONE)).thenReturn(new CompositionResourceAuthority.ResourceCheck(
                        Set.of(), Set.of(), List.of()));
        var refusal = assertThrows(CompositionService.ValidationException.class,
                () -> service.publishWorkflow("tenant", "workspace", w.id()));
        assertTrue(refusal.result.issues().stream().anyMatch(issue -> issue.code().equals("MISSING_ENTITLEMENT")));
        var scope = new CompositionAccess.Scope("tenant","workspace","actor");
        org.mockito.Mockito.when(resources.workflowGrants(saved, scope)).thenReturn(Set.of("video.edit@1"));
        assertThrows(CompositionService.ValidationException.class,
                () -> service.publishWorkflow("tenant", "workspace", w.id()));
        org.mockito.Mockito.when(resources.workflowGrants(saved, scope)).thenReturn(Set.of("video.edit@2"));
        var published = service.publishWorkflow("tenant", "workspace", w.id());
        assertEquals(required, published.entitlements());
        assertThrows(IllegalArgumentException.class, () -> lower(published));

    }
}
