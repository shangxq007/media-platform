package com.example.platform.render.api;

import com.example.platform.render.app.RenderJobService;
import org.springframework.web.bind.annotation.*;

/** Public projection of canonical job state and the exact accepted graph output. */
@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{jobId}")
public class GraphRenderResultController {
    private final RenderJobService jobs;
    public GraphRenderResultController(RenderJobService jobs) { this.jobs = jobs; }

    @GetMapping("/result")
    public Result result(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String jobId) {
        var job = jobs.getResult(tenantId, projectId, jobId);
        return new Result(job.renderJobId(), job.status(), job.attemptId(), job.generation(),
                job.finalArtifactId(), job.failureCode());
    }

    @GetMapping("/status-history")
    public java.util.List<com.example.platform.render.app.dto.StatusHistoryResponse> history(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String jobId) {
        return jobs.getStatusHistory(tenantId, projectId, jobId);
    }
    @PostMapping("/cancel")
    public com.example.platform.render.app.dto.RenderJobResponse cancel(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String jobId) {
        jobs.getByIdAndProject(tenantId,projectId,jobId);
        return jobs.cancel(jobId,tenantId);
    }
    public record Result(String renderJobId,String status,String attemptId,Long generation,String finalArtifactId,String failureCode) {}
}
