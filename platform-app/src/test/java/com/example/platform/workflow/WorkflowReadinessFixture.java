package com.example.platform.workflow;

import com.example.platform.workflow.temporal.AppTemporalProperties;
import io.temporal.worker.WorkerFactory;
import java.util.Optional;

/** Exercise the live owner without exposing workflow configuration to Web. */
public final class WorkflowReadinessFixture {
    private final AppTemporalProperties properties = new AppTemporalProperties();
    private final WorkflowReadiness owner;

    public WorkflowReadinessFixture(WorkerFactory workers) {
        properties.setEnabled(true);
        properties.setFailOnMissingWorker(true);
        owner = new WorkflowReadiness(Optional.of(properties), Optional.of(workers));
    }

    public WorkflowReadiness owner() {
        return owner;
    }

    public void disable() {
        properties.setEnabled(false);
    }
}
