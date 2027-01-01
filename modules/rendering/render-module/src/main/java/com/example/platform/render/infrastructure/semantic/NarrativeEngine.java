package com.example.platform.render.infrastructure.semantic;

import com.example.platform.identity.api.project.ProjectScopeQueries;
import com.example.platform.render.app.RenderSurfaceAuthorization;
import com.example.platform.render.infrastructure.RenderJobRepository;
import com.example.platform.render.infrastructure.semantic.SemanticGraph.Outcome;
import com.example.platform.render.infrastructure.unified.UnifiedGraphRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NarrativeEngine {
    private final RenderJobRepository jobs;
    private final RenderSurfaceAuthorization authorization;
    private final ProjectScopeQueries projects;
    private final UnifiedGraphRepository graphs;

    public NarrativeEngine(RenderJobRepository jobs, RenderSurfaceAuthorization authorization,
            ProjectScopeQueries projects, UnifiedGraphRepository graphs) {
        this.jobs = jobs;
        this.authorization = authorization;
        this.projects = projects;
        this.graphs = graphs;
    }

    // ProjectScopeQueries locks the resolved workspace for the enclosing transaction.
    @Transactional
    public SemanticGraph explain(String jobId) {
        var job = jobs.findKey(jobId).orElseThrow(NarrativeEngine::unavailable);
        String tenant = job.tenant().value();
        String project = job.project().value();
        authorization.requireProjectRead(tenant, project);
        var scope = projects.resolveForAcceptance(tenant, project);
        if (!tenant.equals(scope.tenantId()) || !project.equals(scope.projectId()) || scope.workspaceId().isBlank()) {
            throw unavailable();
        }
        var graph = graphs.loadForJob(jobId, scope).orElseThrow(NarrativeEngine::unavailable);
        boolean denied = graph.nodes().stream().anyMatch(n -> n.denied("COMMERCIAL_DECISION_NODE"));
        boolean policy = graph.nodes().stream().anyMatch(n -> n.denied("POLICY_DECISION_NODE"));
        Outcome outcome = switch (graph.status()) {
            case "COMPLETED" -> Outcome.COMPLETED;
            case "FAILED" -> Outcome.FAILED;
            case "CANCELLED" -> Outcome.CANCELLED;
            case "ACTIVE" -> denied ? Outcome.REJECTED : Outcome.IN_PROGRESS;
            default -> throw unavailable();
        };
        String explanation = switch (outcome) {
            case COMPLETED -> "Your render job completed successfully.";
            case FAILED -> "Your render job failed.";
            case REJECTED -> "Your render job was rejected.";
            case IN_PROGRESS -> "Your render job is being processed.";
            case CANCELLED -> "Your render job was cancelled.";
        };
        String decision = denied ? "The request did not meet the admission requirements."
                : policy ? "The request did not meet the policy requirements."
                : "No refusal was recorded.";
        return new SemanticGraph(outcome, explanation, decision, graph.nodes().size());
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Render explanation unavailable");
    }
}
