package com.example.platform.workflow.plan;

import static com.example.platform.workflow.plan.WorkflowPlan.*;
import static com.example.platform.workflow.plan.WorkflowPlan.Kind.*;

import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import java.util.*;

/** The new creative profile uses existing PlanWalk nodes. The disjoint port names survive
 * canonical plan serialization, so an archived plan never changes interpretation. */
public final class CreativePorts {
    private CreativePorts() {}

    public static final String VERSION = "creative.v2";
    public record Port(String name, Source source, String type, boolean acceptsDefault) {
        private Port(String name, Source source, String type) { this(name, source, type, false); }
    }
    public record Action(Kind kind, String label, List<Port> inputs, String output, int maximum) {}
    public record Profile(String schema, int maximumNodes, int minimumSeconds, int maximumSeconds,
                          List<Action> actions) {}

    // One scalar per input. Only one placement can be included in an individual proposal.
    public static final Profile PROFILE = new Profile(VERSION, 100, 1, 86400, List.of(
            new Action(SEQUENCE, "Ordered steps", List.of(), "Control", 100),
            new Action(READ_MARK, "Read source evidence", List.of(new Port("source", Source.INPUT, "SourceMark")), "Evidence", 100),
            new Action(RETURN_MARK, "Return evidence", List.of(new Port("evidence", Source.RESULT, "Evidence")), "Observation", 100),
            new Action(READ_TARGET, "Inspect occurrence", List.of(new Port("placement", Source.INPUT, "ShotSelection")), "Occurrence", 1),
            new Action(WAIT, "Review selection", List.of(), "Approval", 1),
            new Action(PREPARE_PROPOSAL, "Prepare reviewed choice", List.of(
                    new Port("target", Source.RESULT, "Occurrence"), new Port("title", Source.INPUT, "Text", true)), "Proposal", 1)));

    public static boolean composed(WorkflowPlan plan) {
        return plan.nodes().stream().anyMatch(n -> n.kind() == READ_MARK && n.bindings().containsKey("source")
                || n.kind() == READ_TARGET && n.bindings().containsKey("placement"));
    }

    private static Action action(Node n) {
        return PROFILE.actions().stream().filter(a -> a.kind() == n.kind()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported creative action at " + n.id()));
    }

    static void declarations(UserWorkflowDefinition definition, WorkflowPlan plan) {
        var expected = new HashMap<String, Port>();
        for (var n : plan.nodes()) {
            for (var port : action(n).inputs()) {
                if (port.source() != Source.INPUT) continue;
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
        if (depth != 1 || byId.get(plan.rootNodeId()).kind() != SEQUENCE)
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
                if (ref == null || ref.source() != port.source())
                    throw new IllegalArgumentException("Required port " + n.id() + "." + port.name());
                if (port.source() == Source.RESULT) {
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
                    if (!counts.containsKey(READ_TARGET)) throw new IllegalArgumentException("Inspect placement before review");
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
        if (!unused.isEmpty() || !(counts.containsKey(RETURN_MARK) || counts.containsKey(PREPARE_PROPOSAL)))
            throw new IllegalArgumentException("Connect each read to a typed output");
    }
}
