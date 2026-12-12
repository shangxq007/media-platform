package com.example.platform.workflow.plan;

import static com.example.platform.workflow.plan.WorkflowPlan.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CreativePlanTest {
    private final WorkflowPlanCodec codec = new WorkflowPlanCodec();

    private WorkflowPlan plan() {
        var nodes = List.of(Node.control("root",Kind.SEQUENCE),Node.control("positive",Kind.SEQUENCE),
                codec.decodeNode("""
                    {"id":"m","kind":"READ_MARK","bindings":{"mark":{"source":"INPUT","key":"mark"}}}
                    """),
                codec.decodeNode("""
                    {"id":"t","kind":"READ_TARGET","bindings":{"target":{"source":"INPUT","key":"target"}}}
                    """),
                codec.decodeNode("""
                    {"id":"c","kind":"CHOICE","predicate":{"left":{"source":"RESULT","key":"m.decision"},
                    "comparison":"EQUAL","expectedJson":"\\"INTEREST\\""}}
                    """),
                codec.decodeNode("""
                    {"id":"w","kind":"WAIT","waitSpec":{"kind":"APPROVAL","timeoutMillis":1000}}
                    """),
                codec.decodeNode("""
                    {"id":"p","kind":"PREPARE_PROPOSAL","bindings":{"mark":{"source":"RESULT","key":"m"},
                    "target":{"source":"RESULT","key":"t"},"title":{"source":"INPUT","key":"title"}}}
                    """),
                codec.decodeNode("""
                    {"id":"out","kind":"RETURN_MARK","bindings":{"mark":{"source":"RESULT","key":"m"}}}
                    """));
        return new WorkflowPlan(1,"def",1,"tenant","project","root",nodes,List.of(
                new ControlEdge("root","m",0),new ControlEdge("root","t",1),new ControlEdge("root","c",2),
                new ControlEdge("c","positive",0),new ControlEdge("c","out",1),
                new ControlEdge("positive","w",0),new ControlEdge("positive","p",1)));
    }

    @Test void readableAndBound() {
        var p = plan();
        assertEquals(codec.encode(p),codec.encode(codec.decode(codec.encode(p))));
        new WorkflowDataValidation().validate(p,Map.of("mark","{}","target","{}","title","\"Edit\""));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowDataValidation().validate(p,Map.of()));
    }

    @Test void rejectUnrepresentableOrUnsafeGraphs() {
        String valid = codec.encode(plan());
        for (var change : List.of(List.of("APPROVAL","SIGNAL"),List.of("1000","86401000"),
                List.of("m.decision","p.decision"), List.of("INTEREST","EXCLUDE"),
                List.of("READ_TARGET","OPERATION_INVOCATION"),List.of("RETURN_MARK","SUBWORKFLOW"),
                List.of("\"childId\":\"w\"","\"childId\":\"root\""),
                List.of("\"childId\":\"p\"","\"childId\":\"w\""),
                List.of("\"key\":\"title\"","\"key\":\"url\""))) {
            var invalid = valid.replace(change.getFirst(),change.getLast());
            assertNotEquals(valid, invalid);
            assertThrows(IllegalArgumentException.class, () -> codec.decode(invalid), change.toString());
        }
    }
}
