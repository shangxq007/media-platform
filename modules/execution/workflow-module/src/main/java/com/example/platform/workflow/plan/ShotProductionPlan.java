package com.example.platform.workflow.plan;

import java.util.List;

/** The project shot-production command admits this exact process and its immutable input. */
public final class ShotProductionPlan {
    public static final String DEFINITION = "platform.shot-picture-delivery";
    public static final String STEP = "picture";
    public static final String OUTPUT_STEP = WorkflowStepIdentity.root(STEP);
    private ShotProductionPlan() {}

    public static WorkflowPlan forProject(String tenant, String project) {
        var node = WorkflowPlan.Node.control(STEP, WorkflowPlan.Kind.PRODUCE_SHOT_PICTURE);
        return new WorkflowPlan(1, DEFINITION, 1, tenant, project, STEP, List.of(node), List.of());
    }
}
