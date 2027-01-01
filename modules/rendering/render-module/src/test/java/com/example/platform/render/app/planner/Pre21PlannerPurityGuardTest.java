package com.example.platform.render.app.planner;

import static com.example.platform.render.app.planner.PlanningSources.*;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.example.platform.render.domain.renderplan.*;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.identity.CapabilityId;

/**
 * PRE-#21 structural guard — planner purity (C1/C2/C3).
 *
 * Mechanically proves the logical planner has ZERO mutable-runtime
 * dependencies:
 *
 *   LOGICAL_PLANNER_RUNTIME_MUTABLE_READ_COUNT = 0
 *   LOGICAL_PLANNING_RUNTIME_INFRASTRUCTURE_LEAK_COUNT = 0
 *
 * Forbidden dependencies (constructor/field/import) in the planner package:
 *   ProductRuntimeService, ProducerRuntimeService, CapabilityResolutionService,
 *   and any runtime registry/service-locator type.
 *
 * Symbol-set bounded; false-positive resistant (test files excluded).
 */
class Pre21PlannerPurityGuardTest {

    private static final List<String> FORBIDDEN_RUNTIME_SYMBOLS = List.of(
            "ProductRuntimeService",
            "ProducerRuntimeService",
            "CapabilityResolutionService",
            "ExecutionBackendRegistry",
            "ServiceLocator");

    @Test
    void plannerHasNoMutableRuntimeDependency() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path f : plannerProductionFiles()) {
            List<String> lines = Files.readAllLines(f);
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) {
                    continue;
                }
                for (String sym : FORBIDDEN_RUNTIME_SYMBOLS) {
                    if (t.contains(sym)) {
                        violations.add(f.getFileName() + ":" + (i + 1) + ": " + t);
                    }
                }
            }
        }
        assertEquals(List.of(), violations,
                "LOGICAL_PLANNER_RUNTIME_MUTABLE_READ_COUNT must be 0 — planner package must not "
                        + "reference mutable runtime services");
    }

    @Test
    void plannerDependsOnlyOnFrozenContextAndDomain() throws IOException {
        // Constructor/field surface must not include runtime service types.
        for (Path f : plannerProductionFiles()) {
            String c = Files.readString(f);
            for (String sym : FORBIDDEN_RUNTIME_SYMBOLS) {
                assertTrue(!c.contains("private final " + sym + " ")
                                && !c.contains("public " + sym + "("),
                        f.getFileName() + " must not hold " + sym + " as field/ctor dependency");
            }
        }
    }

    @Test
    void frozenPlanningContextExistsAndIsImmutable() {
        assertTrue(RenderPlanningInput.class.isRecord());
        assertEquals(List.of(VerifiedRenderSemanticSnapshot.class, RenderRequest.class,
                        SourceResolutionInput.class, CapabilityContext.class),
                java.util.Arrays.stream(RenderPlanningInput.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getType).toList());

        var artifact = new ArtifactId("test-input");
        var states = new java.util.HashMap<ArtifactId, RenderSourceResolutionState>();
        states.put(artifact, RenderSourceResolutionState.RESOLVED);
        var input = new SourceResolutionInput(states);
        states.clear();
        assertEquals(RenderSourceResolutionState.RESOLVED, input.states().get(artifact));
        assertThrows(UnsupportedOperationException.class, input.states()::clear);

        var capabilities = new java.util.HashSet<CapabilityId>();
        var capability = CapabilityId.of("render.test");
        capabilities.add(capability);
        var context = new CapabilityContext(capabilities);
        capabilities.clear();
        assertTrue(context.supports(capability));
        assertThrows(UnsupportedOperationException.class, context.availableCapabilities()::clear);
        assertTrue(productionJavaFiles().stream().noneMatch(p -> p.endsWith("FrozenPlanningContext.java")));
    }
}
