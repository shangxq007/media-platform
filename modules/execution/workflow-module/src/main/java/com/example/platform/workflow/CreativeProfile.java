package com.example.platform.workflow;

import static com.example.platform.workflow.plan.WorkflowPlan.Kind.*;
import com.example.platform.workflow.plan.WorkflowPlan.Source;
import java.util.List;

/** The public description of supported creative inputs and outputs.
 * Wire names come from the workflow vocabulary. Only the compiler can validate a plan. */
public final class CreativeProfile {
    private CreativeProfile() {}

    /** Read views only. Definition persistence, activation and validation remain internal. */
    public interface Definition {
        List<? extends Input> parameters();
        List<? extends Step> nodes();

        default boolean usesTypedPorts() {
            return parameters().stream().anyMatch(input -> VERSION.equals(input.schemaRef()));
        }
    }

    public interface Input {
        String parameterId();
        String name();
        String type();
        String schemaRef();
        boolean required();
        String defaultValueRef();
    }

    public interface Step {
        String nodeId();
        String nodeType();
    }

    public static final String VERSION = "creative.v2";
    public record Port(String name, String source, String type, boolean acceptsDefault) {
        private Port(String name, Source source, String type) { this(name, source.name(), type, false); }
    }
    public record Action(String kind, String label, List<Port> inputs, String output, int maximum) {}
    public record Profile(String schema, int maximumNodes, int minimumSeconds, int maximumSeconds,
                          List<Action> actions) {}

    // One scalar per input. Only one placement can be included in an individual proposal.
    public static final Profile PROFILE = new Profile(VERSION, 100, 1, 86400, List.of(
            new Action(SEQUENCE.name(), "Ordered steps", List.of(), "Control", 100),
            new Action(READ_MARK.name(), "Read source evidence", List.of(new Port("source", Source.INPUT, "SourceMark")), "Evidence", 100),
            new Action(RETURN_MARK.name(), "Return evidence", List.of(new Port("evidence", Source.RESULT, "Evidence")), "Observation", 100),
            new Action(READ_TARGET.name(), "Inspect occurrence", List.of(new Port("placement", Source.INPUT, "ShotSelection")), "Occurrence", 1),
            new Action(WAIT.name(), "Review selection", List.of(), "Approval", 1),
            new Action(PREPARE_PROPOSAL.name(), "Prepare reviewed choice", List.of(
                    new Port("target", Source.RESULT, "Occurrence"), new Port("title", Source.INPUT.name(), "Text", true)), "Proposal", 1)));
}
