package com.example.platform.workflow.plan;

import static com.example.platform.workflow.plan.WorkflowPlan.*;
import static com.example.platform.workflow.CreativeProfile.*;

import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import java.util.*;

/** The new creative profile uses existing PlanWalk nodes. The disjoint port names survive
 * canonical plan serialization, so an archived plan never changes interpretation. */
public final class CreativePorts {
    private CreativePorts() {}

    public static boolean composed(WorkflowPlan plan) {
        return plan.nodes().stream().anyMatch(n -> n.kind() == Kind.READ_MARK && n.bindings().containsKey("source")
                || n.kind() == Kind.READ_TARGET && n.bindings().containsKey("placement"));
    }

    private static Action action(Node n) {
        return PROFILE.actions().stream().filter(a -> a.kind().equals(n.kind().name())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported creative action at " + n.id()));
    }

    static void declarations(UserWorkflowDefinition definition, WorkflowPlan plan) {
        var expected = new HashMap<String, Port>();
        for (var n : plan.nodes()) {
            for (var port : action(n).inputs()) {
                if (!Source.INPUT.name().equals(port.source())) continue;
                var ref = n.bindings().get(port.name());
                if (ref == null || !ref.key().matches("[A-Za-z0-9_-]{1,64}")
                        || Set.of("intent", "reuse", "target", "mark").contains(ref.key())
                        || expected.putIfAbsent(ref.key(), port) != null)
                    throw new IllegalArgumentException("Missing, reserved or duplicate input at " + n.id());
            }
        }
        for (var slot : definition.parameters()) {
            var port = expected.remove(slot.parameterId());
            String fallback = slot.defaultValueRef();
            boolean validDefault = port != null && port.acceptsDefault() && fallback != null
                    && !fallback.isBlank() && fallback.length() <= 100;
            if (!VERSION.equals(slot.schemaRef()) || port == null || !port.type().equals(slot.type())
                    || slot.name().length() > 80 || (slot.required() ? fallback != null : !validDefault))
                throw new IllegalArgumentException("Incompatible role " + slot.parameterId());
        }
        if (!expected.isEmpty()) throw new IllegalArgumentException("Undeclared workflow input");
    }

    // Called after structural validation. Only ordered composition can carry review authority.
    // Nested sequences are flattened in the exact order PlanWalk will visit them.
    static void validate(WorkflowPlan plan, int depth) {
        Map<String, Node> byId = new HashMap<>();
        plan.nodes().forEach(n -> byId.put(n.id(), n));
        if (depth != 1 || byId.get(plan.rootNodeId()).kind() != Kind.SEQUENCE)
            throw new IllegalArgumentException("Standalone ordered composition required");
        var queue = new ArrayDeque<Node>();
        queue.push(byId.get(plan.rootNodeId()));
        var results = new HashMap<String, String>();
        var unused = new HashSet<String>();
        var counts = new EnumMap<Kind, Integer>(Kind.class);
        boolean approved = false;
        while (!queue.isEmpty()) {
            var n = queue.pop();
            var spec = action(n);
            if (counts.merge(n.kind(), 1, Integer::sum) > spec.maximum()
                    || n.bindings().size() != spec.inputs().size())
                throw new IllegalArgumentException("Check cardinality at " + n.id());
            for (var port : spec.inputs()) {
                var ref = n.bindings().get(port.name());
                if (ref == null || !port.source().equals(ref.source().name()))
                    throw new IllegalArgumentException("Required port " + n.id() + "." + port.name());
                if (Source.RESULT.name().equals(port.source())) {
                    if (!port.type().equals(results.get(ref.key())))
                        throw new IllegalArgumentException("Expected earlier " + port.type() + " at " + n.id());
                    unused.remove(ref.key());
                }
            }
            switch (n.kind()) {
                case SEQUENCE -> plan.edges().stream().filter(e -> e.parentId().equals(n.id()))
                        .sorted(Comparator.comparingInt(ControlEdge::order).reversed())
                        .forEach(e -> queue.push(byId.get(e.childId())));
                case READ_MARK, READ_TARGET -> {
                    results.put(n.id(), spec.output());
                    unused.add(n.id());
                }
                case WAIT -> {
                    if (!counts.containsKey(Kind.READ_TARGET)) throw new IllegalArgumentException("Inspect placement before review");
                    CreativePlan.requireApproval(n);
                    approved = true;
                }
                case PREPARE_PROPOSAL -> {
                    if (!approved) throw new IllegalArgumentException("A human must first approve this selection");
                }
                case RETURN_MARK -> { /* read-only terminal */ }
                default -> throw new IllegalArgumentException("Unsupported action");
            }
        }
        if (!unused.isEmpty() || !(counts.containsKey(Kind.RETURN_MARK) || counts.containsKey(Kind.PREPARE_PROPOSAL)))
            throw new IllegalArgumentException("Connect each read to a typed output");
    }
}
