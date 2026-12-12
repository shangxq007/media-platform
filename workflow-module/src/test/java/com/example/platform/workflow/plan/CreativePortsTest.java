package com.example.platform.workflow.plan;

import static com.example.platform.workflow.plan.WorkflowPlan.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class CreativePortsTest {
    private final WorkflowPlanCodec codec = new WorkflowPlanCodec();

    private Node read(String id, String input) {
        return codec.decodeNode("""
                {"id":"%s","kind":"READ_MARK","bindings":{"source":{"source":"INPUT","key":"%s"}}}
                """.formatted(id,input));
    }

    private Node emit(String id, String source) {
        return codec.decodeNode("""
                {"id":"%s","kind":"RETURN_MARK","bindings":{"evidence":{"source":"RESULT","key":"%s"}}}
                """.formatted(id,source));
    }

    private final Node inspect = codec.decodeNode("""
            {"id":"here","kind":"READ_TARGET","bindings":{"placement":{"source":"INPUT","key":"where"}}}
            """);
    private final Node review = codec.decodeNode("""
            {"id":"ask","kind":"WAIT","waitSpec":{"kind":"APPROVAL","timeoutMillis":13000}}
            """);
    private final Node edit = codec.decodeNode("""
            {"id":"prepare","kind":"PREPARE_PROPOSAL","bindings":{"target":{"source":"RESULT","key":"here"},
             "title":{"source":"INPUT","key":"caption"}}}
            """);

    private WorkflowPlan graph(Node... steps) {
        var nodes = new ArrayList<Node>();
        nodes.add(Node.control("first", Kind.SEQUENCE));
        var edges = new ArrayList<ControlEdge>();
        for (var step : steps) {
            nodes.add(step);
            edges.add(new ControlEdge("first",step.id(),edges.size()));
        }
        return new WorkflowPlan(1,"demo",3,"tenant","project","first",nodes,edges);
    }

    @Test void repeatedReadsAndVariableOutputsWithNoEditingDependencies() {
        for (var plan : List.of(graph(read("a","left"),emit("b","a")),
                graph(read("a","left"),read("c","right"),emit("d","c"),emit("b","a")),
                graph(read("a","left"),emit("b","a"),emit("other","a")))) {
            var decoded = codec.decode(codec.encode(plan));
            assertEquals(codec.digest(plan),codec.digest(decoded));
            new WorkflowDataValidation().validate(decoded,Map.of("left","{}","right","{}"));
            assertThrows(IllegalArgumentException.class, () -> new WorkflowDataValidation().validate(decoded,Map.of()));
        }
    }

    @Test void independentChoiceAndCombinedFormUseSameReviewedPlacement() {
        for (var plan : List.of(graph(inspect,review,edit),
                graph(read("other","reference"),inspect,emit("show","other"),review,edit))) {
            assertTrue(CreativePorts.composed(codec.decode(codec.encode(plan))));
            new WorkflowDataValidation().validate(plan,Map.of("where","{}","caption","\"Choice\"","reference","{}"));
        }
    }

    @Test void noBypassOrUnsupportedFlow() {
        for (var plan : List.of(graph(inspect,edit),graph(review,inspect,edit),graph(inspect,edit,review),
                graph(inspect,review),graph(inspect,review,review,edit),graph(emit("b","a"),read("a","left")),
                graph(read("a","left"),emit("a","a")),graph(read("a","left")),
                graph(read("a","left"),emit("b","missing")),graph(read("here","left"),review,edit),
                graph(inspect,review,edit,emit("wrong","here")),graph(inspect,review,edit,Node.control("x",Kind.PARALLEL)))) {
            assertThrows(IllegalArgumentException.class, () -> codec.encode(plan));
        }
    }

    @Test void nestedSequenceMustDominatePreparation() {
        var nodes=List.of(Node.control("start",Kind.SEQUENCE),Node.control("sub",Kind.SEQUENCE),inspect,review,edit);
        for (boolean ordered : List.of(true,false)) {
            var plan=new WorkflowPlan(1,"flow",1,"t","p","start",nodes,List.of(
                    new ControlEdge("start","here",0),new ControlEdge("start","sub",1),
                    new ControlEdge("sub","ask",ordered ? 0 : 1),new ControlEdge("sub","prepare",ordered ? 1 : 0)));
            if (ordered) assertDoesNotThrow(()->codec.encode(plan));
            else assertThrows(IllegalArgumentException.class,()->codec.encode(plan));
        }
    }
}
