package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.creative.SourceInterest;
import com.example.platform.creative.ProjectCreativeVersions;
import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.config.render.ShotRepresentativeFrames;
import com.example.platform.config.render.SourceCutCandidates;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/source-observations")
public class SourceObservationController {
    private final TimelineProjectAuthorizationService access;
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final SourceCutCandidates decoder;
    private final ProjectCreativeVersions versions;
    public SourceObservationController(TimelineProjectAuthorizationService access, ArtifactProjectAuthorizationPort assets,
                                      ArtifactSourceFactsQuery facts, SourceCutCandidates decoder, ProjectCreativeVersions versions) {
        this.access=access; this.assets=assets; this.facts=facts; this.decoder=decoder; this.versions=versions;
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceObservationRequest", requiredProperties={"source","start","end"})
    public record Request(SourceInterest.Source source,String start,String end) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceObservationVersion", requiredProperties={"pin","observation"})
    public record Observed(CreativeAsset.Pin pin,SourceCutCandidates.SourceScan observation) {}
    @PostMapping("/{id}")
    public Observed analyze(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@RequestBody Request request) {
        access.requireWrite(tenant,project);
        assets.requireRead(tenant,project);
        var source=request.source();
        if (source==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A pinned video source is required");
        var original=facts.findForRepresentation(tenant,project,new ArtifactId(source.artifactId()),ContentDigest.sha256(source.contentDigest()))
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Original unavailable"));
        var stream=original.streams().stream().filter(s->s.streamId().equals(source.streamId())).findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Stream unavailable"));
        var start=CameraMotion.clock(request.start(),"start");
        var end=CameraMotion.clock(request.end(),"end");
        if (stream.stillImage() || stream.evidence()==null || original.videoIssue(stream.streamId(),start,end,false).isPresent())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Verified timed video required throughout the analysis interval");
        try {
            var scan=decoder.scanOriginal(tenant,project,source.artifactId(),source.contentDigest(),source.streamId(),
                    stream.evidence().streamIndex(),start,end);
            return new Observed(versions.save(tenant,project,ProjectCreativeVersions.Kind.SOURCE_OBSERVATION,id,0,scan.analyzer(),scan),scan);
        } catch (ShotRepresentativeFrames.Unavailable | SourceCutCandidates.Unavailable e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Original frames unavailable or interval exceeds inspection limits");
        }
    }
    @GetMapping("/{id}/versions/{version}")
    public SourceCutCandidates.SourceScan read(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
                                                @PathVariable int version,@RequestParam String digest) {
        assets.requireRead(tenant,project);
        var result=versions.read(tenant,project,ProjectCreativeVersions.Kind.SOURCE_OBSERVATION,
                new CreativeAsset.Pin(id,version,digest),SourceCutCandidates.SourceScan.class);
        facts.requireOriginal(tenant,project,new ArtifactId(result.artifactId()),ContentDigest.sha256(result.contentDigest()));
        return result;
    }
}
