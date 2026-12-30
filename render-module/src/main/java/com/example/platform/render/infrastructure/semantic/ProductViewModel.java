package com.example.platform.render.infrastructure.semantic;

/** Status of a render. Artifact delivery is authorized separately. */
public record ProductViewModel(String jobId, String statusLabel, String statusSeverity,
        ExecutionSummary executionSummary) {
    static ProductViewModel from(String jobId, SemanticGraph graph) {
        var outcome = graph.outcome();
        return new ProductViewModel(jobId, outcome.label, outcome.severity,
                new ExecutionSummary(outcome.label, graph.explanation(), graph.stepCount()));
    }

    public record ExecutionSummary(String status, String explanation, int stepCount) {}
}
