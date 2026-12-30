package com.example.platform.composition;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.artifact.app.ArtifactWorkspaceAccessQuery;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.composition.app.*;
import com.example.platform.composition.domain.CompositionModels.*;
import com.example.platform.execution.admission.ProviderBoundExecutionPlan;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class CompositionAdmissionServiceResolutionTest {
    @Test void productionEntryUsesAuthenticatedScopeAndResolverFacts() {
        var repo = mock(CompositionAdmissionRepository.class); var charge = mock(CompositionQuotaChargePort.class);
        var results = mock(CompositionResultRepository.class); var access = mock(CompositionAccess.class);
        when(access.resolve("workspace-selection")).thenReturn(new CompositionAccess.Scope("tenant", "workspace", "actor"));
        var workflow = workflow(Set.of());
        var revisions = (CompositionPublishedRevisionAuthority) (t,w,id,v) -> Optional.of(new CompositionPublishedRevisionAuthority.PublishedRevision(workflow, "server-fingerprint"));
        var resources = (CompositionResourceResolver) (wf,t,w) -> new CompositionResourceResolver.ResourceResolution(Set.of());
        var entitlements = (CompositionEntitlementQuotaResolver) (wf,t,w,a) ->
                new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("server-quota", Map.of("composition", "granted"), new BigDecimal("0.10"));
        var accepted = new java.util.concurrent.atomic.AtomicReference<CompositionAdmissionRepository.AdmissionRecord>();
        when(repo.admit(any())).thenAnswer(inv -> {
            var p = inv.getArgument(0, ProviderBoundExecutionPlan.class);
            var record = new CompositionAdmissionRepository.AdmissionRecord("execution", "tenant", "workspace", "actor",
                    "composition", 1, "server-fingerprint", "key", p.idempotency().requestHash(), 0, "ADMITTED", false, false, p);
            accepted.set(record);
            return record;
        });
        when(repo.claimQuotaCharge(any())).thenReturn(true);
        doAnswer(inv -> {
            var p = accepted.get().plan();
            accepted.set(new CompositionAdmissionRepository.AdmissionRecord("execution", "tenant", "workspace", "actor",
                    "composition", 1, "server-fingerprint", "key", p.idempotency().requestHash(), 0, "ADMITTED", true, true, p));
            return null;
        }).when(repo).markQuotaCharged("execution", new BigDecimal("0.10"));
        when(repo.findByExecutionId(any())).thenAnswer(inv -> Optional.of(accepted.get()));
        var service = new CompositionAdmissionService(repo, charge, results, access, revisions, authority(), resources, entitlements);
        var plan = service.admit(new CompositionAdmissionRequest("workspace-selection", "composition", "1.0", "key", "hash", "cancel", "retry", Map.of()));
        assertEquals("server-fingerprint", plan.plan().planFingerprint().value());
        assertNotEquals("hash", plan.plan().idempotency().requestHash());
        assertTrue(plan.newlyAdmitted() && plan.quotaCharged());
        verify(access).resolve("workspace-selection"); verify(repo).admit(plan.plan()); verify(charge).charge(plan.plan(), "execution");
        assertThrows(IllegalArgumentException.class, () -> service.admit(mock(com.example.platform.execution.planning.PlatformExecutionPlan.class)));
    }

    @Test void noSuccessForUnconfirmedOrOtherActorsCharge() {
        var repo = mock(CompositionAdmissionRepository.class);
        var charge = mock(CompositionQuotaChargePort.class);
        var access = mock(CompositionAccess.class);
        when(access.resolve("workspace")).thenReturn(new CompositionAccess.Scope("tenant", "workspace", "actor"));
        var workflow = workflow(Set.of());
        var service = new CompositionAdmissionService(repo, charge, mock(CompositionResultRepository.class), access,
                (t,w,id,v) -> Optional.of(new CompositionPublishedRevisionAuthority.PublishedRevision(workflow, "fp")),
                authority(), (wf,t,w) -> new CompositionResourceResolver.ResourceResolution(Set.of()),
                (wf,t,w,a) -> new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("quota", Map.of(), new BigDecimal("0.10")));
        var request = new CompositionAdmissionRequest("workspace", "composition", "1.0", "key", null, "cancel", "retry", Map.of());
        var row = new java.util.concurrent.atomic.AtomicReference<CompositionAdmissionRepository.AdmissionRecord>();
        when(repo.admit(any())).thenAnswer(inv -> {
            var p = inv.getArgument(0, ProviderBoundExecutionPlan.class);
            row.set(new CompositionAdmissionRepository.AdmissionRecord("execution", "tenant", "workspace", "actor",
                    "composition", 1, "fp", "key", p.idempotency().requestHash(), 0, "ADMITTED", false, false, p));
            return row.get();
        });
        when(repo.findByExecutionId("execution")).thenAnswer(inv -> Optional.of(row.get()));
        assertThrows(IllegalStateException.class, () -> service.admit(request));
        verifyNoInteractions(charge);
        when(repo.claimQuotaCharge("execution")).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.admit(request));
        verify(repo).deleteUncharged("execution");
        var p = row.get().plan();
        var wrongActor = new CompositionAdmissionRepository.AdmissionRecord("execution", "tenant", "workspace", "other",
                "composition", 1, "fp", "key", p.idempotency().requestHash(), 0, "ADMITTED", true, true, p);
        when(repo.find("tenant", "workspace", "key")).thenReturn(Optional.of(wrongActor));
        var controller = new com.example.platform.composition.api.CompositionController(mock(CompositionService.class), access, service);
        assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.admit(request)).getStatusCode().value());
        var invalid = new CompositionAdmissionRequest("workspace", "other", "1.0", "key", null, "cancel", "retry", Map.of());
        assertEquals(422, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.admit(invalid)).getStatusCode().value());
        verify(charge, times(1)).charge(any(), eq("execution"));
    }

    @Test void compositionUsesOnlyWorkspaceOwnedActiveAssets() {
        var access = mock(ArtifactWorkspaceAccessQuery.class);
        var resolver = new CanonicalCompositionResourceResolver(access);
        var id = new ArtifactId("source");
        var asset = new Artifact(id, "tenant", ContentDigest.sha256("b".repeat(64)), 1,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.AVAILABLE, 1, java.time.Instant.EPOCH);
        var requirement = "RENDER_MASTER|VIDEO|source";
        var template = workflow(Set.of(requirement));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(template, "tenant", "other"));
        verifyNoInteractions(access);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(template, "tenant", "workspace"));
        when(access.findArtifact("tenant", "workspace", id)).thenReturn(Optional.of(asset));
        assertEquals(List.of(requirement), resolver.resolve(template, "tenant", "workspace").references());
        var mismatch = workflow(Set.of("RENDER_MASTER|IMAGE|source"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(mismatch, "tenant", "workspace"));
        when(access.findArtifact("tenant", "workspace", id)).thenReturn(Optional.of(asset.withState(ArtifactState.REGISTERING)));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(template, "tenant", "workspace"));
    }

    private static TemplateWorkflow workflow(Set<String> assets) {
        return new TemplateWorkflow("composition", "1.0", "Composition",
                List.of(new WorkflowStep("source", "media.thumbnail", "1.0", Map.of(), Set.of(), Set.of())), List.of(), List.of(),
                Set.of("media.thumbnail"), Set.of(ExecutionMode.ASYNCHRONOUS), assets,
                List.of(new WorkflowOutput("result", "ImageAsset", "source", "output")),
                new WorkflowEntry("input", new ContractRef("MediaAsset", "1"), "source", "input"),
                new CostEstimate(BigDecimal.ONE, "quota", new BigDecimal("0.10")), new Reliability(true, true, 1), Lifecycle.PUBLISHED, "tenant", "workspace", 1);
    }
    private static CompositionProviderBoundCapabilityAuthority authority() {
        return new CompositionProviderBoundCapabilityAuthority() {
            public List<CapabilityAvailability> publicAvailability() { return List.of(new CapabilityAvailability("media.thumbnail", "1.0", new ContractRef("MediaAsset", "1"), new ContractRef("ImageAsset", "1"), Set.of(), Set.of(), Set.of(ExecutionMode.ASYNCHRONOUS), Availability.AVAILABLE, "ok", new CostEstimate(BigDecimal.ONE, "quota", new BigDecimal("0.10")), new Reliability(true, true, 1), Set.of(), Set.of())); }
            public Optional<CapabilityAvailability> resolve(String id, String version) { return publicAvailability().stream().filter(c -> c.capabilityId().equals(id) && c.version().equals(version)).findFirst(); }
            public Optional<ProviderBoundCapability> resolveProviderBound(String id, String version) { return Optional.of(new ProviderBoundCapability(id, version, "registry:provider", "1.0", "MediaAsset", "1", "ImageAsset", "1")); }
        };
    }
}
