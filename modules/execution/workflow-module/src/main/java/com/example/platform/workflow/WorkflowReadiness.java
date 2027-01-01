package com.example.platform.workflow;

import com.example.platform.workflow.temporal.AppTemporalProperties;
import io.temporal.worker.WorkerFactory;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Existing internal deployment checklist. The scheduler and its configuration stay with Workflow. */
@Service
public final class WorkflowReadiness {
    public record Snapshot(boolean enabled, String namespace, String taskQueue, boolean workerRequired,
            boolean failOnMissingWorker, String executionModeHint, boolean workerHealthy, boolean workerFactoryPresent) {}

    private final AppTemporalProperties properties;
    private final Optional<WorkerFactory> workers;

    public WorkflowReadiness(Optional<AppTemporalProperties> properties, Optional<WorkerFactory> workers) {
        this.properties = properties.orElseGet(AppTemporalProperties::new);
        this.workers = workers;
    }

    public Snapshot current() {
        return new Snapshot(properties.isEnabled(), properties.resolveNamespace(), properties.getTaskQueue(),
                properties.isWorkerRequired(), properties.isFailOnMissingWorker(),
                properties.isEnabled() ? "temporal" : "local",
                workers.map(factory -> factory.isStarted() && !factory.isShutdown()).orElse(false),
                workers.isPresent());
    }
}
