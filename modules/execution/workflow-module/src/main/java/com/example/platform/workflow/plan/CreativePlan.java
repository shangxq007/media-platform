package com.example.platform.workflow.plan;

import static com.example.platform.workflow.plan.WorkflowPlan.*;
import static com.example.platform.workflow.plan.WorkflowPlan.Kind.*;

import com.example.platform.workflow.definition.domain.*;
import java.util.*;

/** Closed creative profile of schema 2. Ordered ownership and data flow are both checked. */
public final class CreativePlan {
    private CreativePlan() {}

    public static boolean leaf(Kind k) {
        return Set.of(READ_MARK, READ_TARGET, RETURN_MARK, PREPARE_PROPOSAL).contains(k);
    }

    public static boolean matches(WorkflowPlan plan) {
        return plan.nodes().stream().anyMatch(n -> leaf(n.kind()));
    }

    /** Applied to new user declarations and admissions, never to historical replay. */
    public static void requireHumanEditing(WorkflowPlan plan) {
        for (var n : plan.nodes()) {
            if (n.childPlan()!=null) requireHumanEditing(n.childPlan().plan());
            if (n.operation()==null) continue;
            var action=n.operation().definitionId().value().strip().toLowerCase(Locale.ROOT);
            if (action.startsWith("timeline.") || Set.of("trim","move","delete","split").contains(action))
                throw new IllegalArgumentException("Human timeline review required at " + n.id());
        }
    }

    static void declarations(UserWorkflowDefinition definition, WorkflowPlan plan) {
        if (!UserWorkflowTriggerBinding.manual().equals(definition.triggerBinding()))
            throw new IllegalArgumentException("Manual start only");
        for (var n : definition.nodes())
            if (!n.inputDeclarations().isEmpty() || !n.outputDeclarations().isEmpty() || n.name().length() > 80)
                throw new IllegalArgumentException("Use fixed creative ports at " + n.nodeId());
        if (CreativePorts.composed(plan)) {
            CreativePorts.declarations(definition, plan);
            return;
        }
        var types = Map.of("mark", "SourceMark", "target", "CreativeTarget", "title", "Text");
        if (definition.parameters().size() != types.size()) throw new IllegalArgumentException("Three typed inputs required");
        var seen = new HashSet<String>();
        for (var p : definition.parameters()) {
            if (!seen.add(p.parameterId()) || !p.type().equals(types.get(p.parameterId()))
                    || !p.required() || !"creative.v1".equals(p.schemaRef())
                    || p.name().length() > 80 || (p.defaultValueRef() != null &&
                    (!p.parameterId().equals("title") || p.defaultValueRef().isBlank() || p.defaultValueRef().length() > 100)))
                throw new IllegalArgumentException("Invalid parameter " + p.parameterId());
        }
    }

    private static List<String> children(WorkflowPlan p, Node n) {
        return p.edges().stream().filter(e -> e.parentId().equals(n.id()))
                .sorted(Comparator.comparingInt(ControlEdge::order)).map(ControlEdge::childId).toList();
    }

    private static Node one(WorkflowPlan p, Kind k) {
        var nodes = p.nodes().stream().filter(n -> n.kind() == k).toList();
        if (nodes.size() != 1) throw new IllegalArgumentException("Expected one " + k);
        return nodes.getFirst();
    }

    private static void bindings(Node n, Map<String, ValueRef> expected) {
        if (!expected.equals(n.bindings())) throw new IllegalArgumentException("Check typed ports at " + n.id());
    }

    static void requireApproval(Node wait) {
        if (wait.waitSpec() == null || wait.waitSpec().kind() != WaitKind.APPROVAL
                || wait.waitSpec().timeoutMillis() < 1000 || wait.waitSpec().timeoutMillis() > 86400000
                || wait.waitSpec().timeoutMillis() % 1000 != 0)
            throw new IllegalArgumentException("Approval must be 1–86400 whole seconds at " + wait.id());
    }

    static void validate(WorkflowPlan p, int depth) {
        if (CreativePorts.composed(p)) {
            CreativePorts.validate(p, depth);
            return;
        }
        if (depth != 1 || p.nodes().size() != 8)
            throw new IllegalArgumentException("Creative steps require a standalone two-branch workflow");
        var mark = one(p, READ_MARK);
        var target = one(p, READ_TARGET);
        var choice = one(p, CHOICE);
        var wait = one(p, WAIT);
        var proposal = one(p, PREPARE_PROPOSAL);
        var output = one(p, RETURN_MARK);
        var sequences = p.nodes().stream().filter(n -> n.kind() == SEQUENCE).toList();
        var root = sequences.stream().filter(n -> n.id().equals(p.rootNodeId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Expected root sequence"));
        var positive = sequences.stream().filter(n -> n != root).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Missing approval sequence"));
        var order = children(p, root);
        if (!(order.equals(List.of(mark.id(),target.id(),choice.id()))
                || order.equals(List.of(target.id(),mark.id(),choice.id()))))
            throw new IllegalArgumentException("Read both project inputs before " + choice.id());
        var condition = choice.predicate();
        if (condition == null || condition.comparison() != Comparison.EQUAL ||
                !condition.left().equals(new ValueRef(Source.RESULT, mark.id() + ".decision")) ||
                !Set.of("\"INTEREST\"", "\"EXCLUDE\"").contains(condition.expectedJson()))
            throw new IllegalArgumentException("Expected mark decision at " + choice.id());
        var match = "\"INTEREST\"".equals(condition.expectedJson());
        var branches = List.of(positive.id(), output.id());
        if (!children(p, choice).equals(match ? branches : branches.reversed())
                || !children(p, positive).equals(List.of(wait.id(), proposal.id())))
            throw new IllegalArgumentException("Only interest after approval may prepare a proposal at " + choice.id());
        requireApproval(wait);
        bindings(mark, Map.of("mark", new ValueRef(Source.INPUT, "mark")));
        bindings(target, Map.of("target", new ValueRef(Source.INPUT, "target")));
        var evidence = new ValueRef(Source.RESULT, mark.id());
        bindings(output, Map.of("mark", evidence));
        bindings(proposal, Map.of("mark", evidence, "target", new ValueRef(Source.RESULT, target.id()),
                "title", new ValueRef(Source.INPUT, "title")));
    }
}
