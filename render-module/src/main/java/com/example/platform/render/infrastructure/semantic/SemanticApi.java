package com.example.platform.render.infrastructure.semantic;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/semantic")
public class SemanticApi {
    private final NarrativeEngine narrative;

    public SemanticApi(NarrativeEngine narrative) {
        this.narrative = narrative;
    }

    @GetMapping("/explain/{jobId}")
    public SemanticExplanationResponse explain(@PathVariable String jobId) {
        var graph = narrative.explain(jobId);
        return new SemanticExplanationResponse(jobId, graph.explanation(), null,
                graph.outcome() == SemanticGraph.Outcome.FAILED ? graph.explanation() : null,
                graph.decisionSummary(), ProductViewModel.from(jobId, graph));
    }

    @GetMapping("/explain/{jobId}/ai")
    public AiExplanationResponse explainForAi(@PathVariable String jobId) {
        return new AiExplanationResponse(jobId, narrative.explain(jobId).toAiPrompt());
    }

    @GetMapping("/status/{jobId}")
    public StatusResponse getStatus(@PathVariable String jobId) {
        var graph = narrative.explain(jobId);
        return new StatusResponse(jobId, graph.outcome().label, graph.outcome().severity, graph.explanation());
    }

    @GetMapping("/cost/{jobId}")
    public CostExplanationResponse getCostExplanation(@PathVariable String jobId) {
        narrative.explain(jobId);
        // Neither admission nor an execution cost constitutes a customer price.
        return new CostExplanationResponse(jobId, "No cost data available", null, null, null);
    }

    public record SemanticExplanationResponse(
            String jobId,
            String explanation,
            String costExplanation,
            String failureExplanation,
            String decisionSummary,
            ProductViewModel viewModel
    ) {}

    public record AiExplanationResponse(
            String jobId,
            String aiPrompt
    ) {}

    public record StatusResponse(
            String jobId,
            String status,
            String severity,
            String explanation
    ) {}

    public record CostExplanationResponse(
            String jobId,
            String explanation,
            Double estimatedCost,
            Double actualCost,
            String currency
    ) {}
}
