package com.example.platform.config.render;

import com.example.platform.artifact.app.ArtifactApplicationQuery;
import com.example.platform.artifact.app.ArtifactProjectScope;
import com.example.platform.execution.binding.BoundGraphInputStore;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.render.api.GraphRenderLifecycle;
import com.example.platform.render.app.RenderJobService;
import com.example.platform.render.app.timeline.RenderJobRevisionPinningService;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Viewer projection of the accepted immutable plan and original revision. No provider or worker identities leave this boundary. */
@Service
public class RenderQualityReceipts {
    private final RenderJobService jobs;
    private final RenderJobRevisionPinningService pinning;
    private final TimelineRevisionQueries revisions;
    private final BoundGraphInputStore inputs;
    private final GraphRenderLifecycle lifecycle;
    private final ArtifactApplicationQuery artifacts;

    public RenderQualityReceipts(RenderJobService jobs,
            RenderJobRevisionPinningService pinning,TimelineRevisionQueries revisions,BoundGraphInputStore inputs,
            GraphRenderLifecycle lifecycle,ArtifactApplicationQuery artifacts) {
        this.jobs=jobs; this.pinning=pinning; this.revisions=revisions;
        this.inputs=inputs; this.lifecycle=lifecycle; this.artifacts=artifacts;
    }

    public record Source(String artifactId,String contentDigest,String medium,String start,String end,
            String qualityRole,String displayTransform) {}
    public record Placement(String trackId,String clipId,String artifactId,String contentDigest,String streamId,
            String sourceStart,String sourceEnd) {}
    public record Receipt(String format,String projectId,String renderJobId,String revisionId,String revisionHash,
            String profile,String bindingDigest,List<Source> boundSources,List<Placement> placements,String status,
            String outputArtifactId,String outputDigest,Long outputBytes) {}

    public Receipt read(String tenantId, String projectId, String jobId) {
        var job=jobs.getByIdAndProject(tenantId,projectId,jobId);
        var reference=inputs.findReference(tenantId,jobId).orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Export binding unavailable"));
        var plan=inputs.load(reference).physicalPlan();
        String revisionId=pinning.getPinnedRevisionId(jobId);
        var snapshot=revisions.getRevisionSnapshotPayload(projectId,tenantId,revisionId).orElseThrow();
        var revision=revisions.findById(projectId,tenantId,revisionId).orElseThrow();
        var document=TimelineDocumentJsonSerializer.deserialize(snapshot.canonicalTimelineJson());
        var placements=document.getTracks().stream().flatMap(t->t.clips().stream().filter(c->c.getArtifactId()!=null)
                .map(c->new Placement(t.trackId(),c.getClipId().value(),c.getArtifactId(),c.getContentDigest(),c.getMediaStreamId(),
                        c.getTrimStart().toString(),c.getTrimEnd().toString()))).toList();
        var bound=plan.units().stream().flatMap(unit->boundSources(unit).stream()).toList();
        var output=lifecycle.find(tenantId,projectId,jobId).map(GraphRenderLifecycle.Status::finalArtifactId)
                .flatMap(id->artifacts.findProjectArtifact(new ArtifactProjectScope(tenantId,projectId),new ArtifactId(id)));
        return new Receipt("render-quality-receipt.v1",projectId,jobId,revisionId,revision.contentHash(),job.profile(),
                plan.digest().sha256Hex(),bound,placements,job.status(),output.map(a->a.artifactId().value()).orElse(null),
                output.map(a->a.contentDigest().canonicalValue()).orElse(null),output.map(a->a.byteLength()).orElse(null));
    }

    private static List<Source> boundSources(PhysicalPlanUnit unit) {
        var window=unit.temporalWindow();
        return unit.typedInputs().stream().map(i->i.sourceArtifact()).filter(java.util.Objects::nonNull)
                .map(pin->new Source(pin.artifactId().value(),pin.contentDigest().canonicalValue(),
                        "audio-decode".equals(unit.operationKey()) ? "AUDIO" : "VIDEO",
                        window==null ? null : window.start().toString(),window==null ? null : window.end().toString(),
                        "REVISION_PINNED_ORIGINAL",unit.pictureProcessing()==null ? "direct" : unit.pictureProcessing().canonical())).toList();
    }
}
