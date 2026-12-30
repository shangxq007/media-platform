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

/** The pure planner consumes each node's platform requirement, never a task or product type. */
class Pre21CapabilityAuthorityGuardTest {

    @Test
    void resolverDoesNotInventCapabilityRequirements() throws IOException {
        var violations = new ArrayList<String>();
        for (Path path : plannerProductionFiles()) {
            var code = Files.readString(path);
            for (String forbidden : List.of("mapToCapability", "resolve(String", "explain(String",
                    "TaskCapability", "switch (productType")) {
                if (code.contains(forbidden)) violations.add(path.getFileName() + " contains " + forbidden);
            }
        }
        assertEquals(List.of(), violations, "RESOLVER_INVENTED_CAPABILITY_REQUIREMENT_COUNT must be 0");
    }

    @Test
    void resolverAcceptsDeclaredCapabilityRequirement() throws ReflectiveOperationException, IOException {
        var accessor = com.example.platform.render.domain.renderplan.RenderNode.class
                .getMethod("capabilityRequirements");
        assertEquals("java.util.List<com.example.platform.extension.domain.CapabilityRequirement>",
                accessor.getGenericReturnType().getTypeName());
        var planner = plannerProductionFiles().stream().filter(p -> p.endsWith("DefaultRenderPlanner.java"))
                .findFirst().orElseThrow();
        String source = Files.readString(planner);
        assertTrue(source.contains("node.capabilityRequirements()"));
        assertTrue(source.contains("input.capabilities().supports(cap.capabilityId())"));
        assertTrue(source.contains("RenderPlanningDiagnosticCode.CAPABILITY_UNAVAILABLE"));
    }

    @Test
    void noOtherProductionClassCallsLegacyResolveByProductType() throws IOException {
        var violations = new ArrayList<String>();
        for (Path file : productionJavaFiles()) {
            if (file.endsWith("CapabilityResolutionService.java")) violations.add(file.toString());
            for (var line : Files.readAllLines(file)) {
                String t = line.stripLeading();
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) continue;
                if (t.contains("capabilityResolver.resolve(") || t.contains("capabilityResolutionService.resolve(")
                        || t.contains("CapabilityResolutionService")) violations.add(file.getFileName() + " " + t);
            }
        }
        assertEquals(List.of(), violations, "LEGACY_MAPPING_CALL_COUNT must be 0");
    }
}
