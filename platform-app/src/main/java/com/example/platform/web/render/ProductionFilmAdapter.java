package com.example.platform.web.render;

import com.example.platform.artifact.app.ArtifactApplicationQuery;
import com.example.platform.artifact.app.ArtifactScope;
import com.example.platform.config.render.OutputFormat;
import com.example.platform.config.render.RenderJobExtentHttpRequest;
import com.example.platform.config.render.RenderJobSubmissionHttpRequest;
import com.example.platform.config.render.RevisionRenderSubmissionService;
import com.example.platform.creative.ProductionFilm;
import com.example.platform.delivery.app.DeliveryService;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.render.app.RenderJobService;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.identity.ArtifactId;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Adapts the existing revision submission and project delivery services to production sets. */
@Component
final class ProductionFilmAdapter implements ProductionFilm {
    private final RevisionRenderSubmissionService renders;
    private final RenderJobService jobs;
    private final DeliveryService deliveries;
    private final ArtifactApplicationQuery artifacts;

    ProductionFilmAdapter(RevisionRenderSubmissionService renders, RenderJobService jobs,
                          DeliveryService deliveries, ArtifactApplicationQuery artifacts) {
        this.renders = renders;
        this.jobs = jobs;
        this.deliveries = deliveries;
        this.artifacts = artifacts;
    }

    @Override
    public String submit(CanonicalActor actor, String revision, int endMillis, String key) {
        var extent = new RenderJobExtentHttpRequest(0L, (long) endMillis, 24, 1, 320, 240);
        var body = new RenderJobSubmissionHttpRequest(revision, extent, OutputFormat.MP4, "default");
        return renders.submit(body, extent.toExtent(), RenderInitiator.from(actor), key).response().renderJobId();
    }

    @Override
    public Job job(String tenant, String project, String jobId) {
        var job = jobs.getByIdAndProject(tenant, project, jobId);
        return new Job(job.id(), job.status());
    }

    @Override
    public Optional<Delivery> findDelivery(String project, String key) {
        return Optional.ofNullable(deliveries.findSelection(project, key)).map(ProductionFilmAdapter::selection);
    }

    @Override
    public Delivery createDelivery(String project, String jobId, String key) {
        return selection(deliveries.create(project, jobId, null, key).delivery());
    }

    private static Delivery selection(DeliveryService.View view) {
        return new Delivery(view.projectId(), view.sourceRenderJobId(), view.timelineRevisionId(),
                view.status(), view.artifactId(), view.deliveryId());
    }

    @Override
    public Measurement measure(String tenant, String project, String jobId, String artifactId) {
        var artifact = artifacts.findArtifact(new ArtifactScope(tenant, project, jobId),
                new ArtifactId(artifactId)).orElseThrow();
        return new Measurement(artifact.byteLength(), artifact.contentDigest().canonicalValue());
    }
}
