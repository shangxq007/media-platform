package com.example.platform.config.render;

import com.example.platform.render.app.RenderJobService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Product lifecycle projection for a RenderJob: stable job + revision + result identity. */
@RestController
public class RenderJobLifecycleController {
    private final RenderJobService jobs;
    public RenderJobLifecycleController(RenderJobService jobs) { this.jobs = jobs; }

    @GetMapping("/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{jobId}/lifecycle")
    public Lifecycle scopedLifecycle(@PathVariable String tenantId, @PathVariable String projectId,
            @PathVariable String jobId) {
        var job = jobs.getResult(tenantId, projectId, jobId);
        return new Lifecycle(job.renderJobId(), job.timelineRevisionId(), job.projectId(), job.status(),
                job.finalArtifactId(), job.failureCode(), job.attemptId(), job.generation());
    }

    public record Lifecycle(String renderJobId, String timelineRevisionId, String projectId,
            String status, String finalArtifactId, String failureCode,
            String attemptId, Long generation) {}
}
