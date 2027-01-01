package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.operation.application.TimelineOperationWireContract;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SemanticTransitionCatalogTest {
    @Test void discoversOnlyRegisteredVersionedOperationsAfterProjectReadAuthorization() {
        var auth = mock(TimelineProjectAuthorizationService.class);
        var controller = new SemanticDefinitionController(auth);
        var catalog = controller.creativeDefinitions("tenant", "project");
        verify(auth).requireRead("tenant", "project");
        var transitions = catalog.stream().filter(row -> row.kind().equals("TRANSITION")).toList();
        assertEquals(Map.of(
                CanonicalTransition.CROSS_DISSOLVE, CanonicalTransition.CROSS_DISSOLVE_VERSION,
                CanonicalTransition.WIPE_LEFT_TO_RIGHT, CanonicalTransition.WIPE_VERSION,
                CanonicalTransition.HORIZONTAL_WIPE, CanonicalTransition.HORIZONTAL_WIPE_VERSION,
                CanonicalTransition.VERTICAL_WIPE, CanonicalTransition.VERTICAL_WIPE_VERSION,
                CanonicalTransition.EASING_WIPE, CanonicalTransition.EASING_WIPE_VERSION,
                CanonicalTransition.HORIZONTAL_PUSH, CanonicalTransition.HORIZONTAL_PUSH_VERSION,
                CanonicalTransition.VERTICAL_PUSH, CanonicalTransition.VERTICAL_PUSH_VERSION),
                transitions.stream().collect(Collectors.toMap(SemanticDefinitionController.CreativeDefinition::definitionId,
                        SemanticDefinitionController.CreativeDefinition::format)));
        var wire = OperationDefinition.V3.ALL.stream().map(TimelineOperationWireContract::describe)
                .collect(Collectors.toSet());
        var operations = new HashSet<String>();
        for (var definition : transitions) {
            var t = definition.transition();
            assertEquals("REVISION_FEASIBILITY", definition.executionCheck());
            assertEquals("VIDEO", t.media());
            assertEquals("1/1", t.defaults().get("duration"));
            assertEquals(definition.operationId(), t.create().id());
            assertEquals(definition.parameters(), t.create().parameters());
            assertEquals("CLIP_SCOPE", t.create().target());
            assertEquals("TRANSITION", t.update().target());
            assertEquals("TRANSITION", t.delete().target());
            for (var action : List.of(t.create(), t.update(), t.delete())) {
                assertTrue(operations.add(action.id()), action.id());
                assertTrue(wire.contains(action), action.id());
                assertEquals(List.of("PREVIEW", "APPLY"), action.invocationModes());
            }
            t.defaults().forEach((key, value) -> {
                var field = t.create().parameters().get(key);
                assertNotNull(field, key);
                assertTrue(field.allowedValues().isEmpty() || field.allowedValues().contains(value), value);
            });
            t.fixedParameters().keySet().forEach(key -> assertFalse(t.create().parameters().containsKey(key), key));
        }
        var legacy = transitions.stream().filter(row -> row.definitionId().equals(CanonicalTransition.WIPE_LEFT_TO_RIGHT))
                .findFirst().orElseThrow().transition();
        assertEquals(Map.of("direction", "LEFT_TO_RIGHT", "curve", "LINEAR"), legacy.fixedParameters());
    }
}
