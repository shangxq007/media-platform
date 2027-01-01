package com.example.platform.composition.fixture;

import com.example.platform.composition.app.*;
import com.example.platform.composition.domain.CompositionModels.*;
import com.example.platform.execution.admission.ProviderBoundExecutionPlan;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Test the actual workflow wire schema and a priced published revision without exposing internal models. */
@org.springframework.modulith.NamedInterface("workflow-tests")
public final class WorkflowFixture {
    private WorkflowFixture() {}

    public static Class<?> templateType() {
        return TemplateWorkflow.class;
    }

    public static final BigDecimal PRICE = new BigDecimal("0.25");

    public static CompositionAdmissionService service(JdbcCompositionAdmissionRepository repo, String actor,
                                                BigDecimal remaining, CompositionQuotaChargePort charge) {
        var scope = mock(CompositionAccess.class);
        when(scope.resolve("workspace-a")).thenReturn(new CompositionAccess.Scope("tenant-a", "workspace-a", actor));
        var metadata = new CostEstimate(BigDecimal.ONE, "quota", PRICE);
        var reliability = new Reliability(true, true, 1);
        var artifact = new ContractRef("Artifact", "1");
        var modes = Set.of(ExecutionMode.ASYNCHRONOUS);
        var workflow = new TemplateWorkflow("composition-a", "1.0", "Image",
                List.of(new WorkflowStep("step", "media.thumbnail", "1", Map.of(), Set.of(), Set.of())),
                List.of(), List.of(), Set.of("media.thumbnail"), modes, Set.of(),
                List.of(new WorkflowOutput("image", "Artifact", "step", "output")),
                new WorkflowEntry("source", artifact, "step", "input"),
                metadata, reliability, Lifecycle.PUBLISHED, "tenant-a", "workspace-a", 3);
        var capabilities = mock(CompositionProviderBoundCapabilityAuthority.class);
        when(capabilities.resolve("media.thumbnail", "1")).thenReturn(Optional.of(new CapabilityAvailability(
                "media.thumbnail", "1", artifact, artifact, Set.of(), Set.of(), modes,
                Availability.AVAILABLE, "ok", metadata, reliability, Set.of(), Set.of())));
        when(capabilities.resolveProviderBound("media.thumbnail", "1")).thenReturn(Optional.of(
                new CompositionProviderBoundCapabilityAuthority.ProviderBoundCapability(
                        "media.thumbnail", "1", "test", "1", "Artifact", "1", "Artifact", "1")));
        return new CompositionAdmissionService(repo, charge, mock(CompositionResultRepository.class), scope,
                (t,w,id,v) -> Optional.of(new CompositionPublishedRevisionAuthority.PublishedRevision(workflow, "d".repeat(64))),
                capabilities, (wf,t,w) -> new CompositionResourceResolver.ResourceResolution(Set.of()),
                (wf,t,w,a) -> new ProviderBoundExecutionPlan.EntitlementQuotaSnapshot("quota", Map.of(), PRICE, remaining));
    }
}
