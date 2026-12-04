package com.example.platform.web.artifact;

import com.example.platform.artifact.app.*;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.SourceStreamEvidence;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.config.mediaexecution.ArtifactCapabilityApplicationService;
import com.example.platform.execution.admission.PlatformExecutionAdmissionPort.*;
import com.example.platform.execution.planning.SourceRepresentationProfile;
import com.example.platform.execution.planning.SourceRepresentationProfile.Purpose;
import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.web.render.TimelineProjectAuthorizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Project-scoped source inspection and technical representations; all writes are formal Artifact capabilities. */
@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/source-media/{artifactId}")
public class SourceRepresentations {
    private final TimelineProjectAuthorizationService access;
    private final ArtifactSourceFactsQuery sources;
    private final ArtifactCapabilityApplicationService executions;
    private final SourceRepresentationHistory history;
    private final ArtifactApplicationQuery artifacts;
    private final ArtifactContentRead contents;
    private final ArtifactRepresentationEvidence proofs;

    public SourceRepresentations(TimelineProjectAuthorizationService access,ArtifactSourceFactsQuery sources,
            ArtifactCapabilityApplicationService executions,SourceRepresentationHistory history,
            ArtifactApplicationQuery artifacts,ArtifactContentRead contents,ArtifactRepresentationEvidence proofs) {
        this.proofs=proofs;
        this.access=access;
        this.sources=sources;
        this.executions=executions;
        this.history=history;
        this.artifacts=artifacts;
        this.contents=contents;
    }

    public record Inspection(String artifactId,String contentDigest,String streamId,String kind,String duration,
            ArtifactSourceFacts.NativePictureRaster codedRaster,String displayAspect,SourceStreamEvidence observation,
            boolean inspectable,boolean spatialEditing,boolean deliverable,String reason,String from,String to,
            List<Interval> usableIntervals) {}
    public record Interval(String start,String end) {}
    public record Create(String contentDigest,String streamId,Purpose purpose,int generation) {}
    public record View(String state,String reason,String sourceArtifactId,String sourceDigest,String streamId,
            String purpose,int generation,String executionId,String artifactId,String outputDigest,Long byteLength,
            Integer width,Integer height,Integer displayWidth,Integer displayHeight,String sourcePlaybackStart,String observationHash,ArtifactRepresentationEvidence.Proof verification) {}

    @GetMapping("/inspection")
    public Inspection inspect(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestParam String contentDigest,@RequestParam String streamId,@RequestParam(required=false) String from,
            @RequestParam(required=false) String to,@RequestParam(defaultValue="false") boolean requireAudio) {
        var facts = facts(tenantId,projectId,artifactId,contentDigest);
        var stream = stream(facts,streamId);
        var start = from == null ? MediaTime.ZERO : MediaTime.parse(from);
        var end = to == null ? facts.duration() : MediaTime.parse(to);
        var spans = stream.decodedCoverage() == null ? List.<ArtifactSourceFacts.PlaybackInterval>of() : stream.decodedCoverage().intervals();
        var e = stream.evidence();
        boolean video = stream.kind() == ArtifactSourceFacts.Kind.VIDEO;
        boolean geometry = video && stream.editableDisplayGeometry();
        String issue;
        if (video) {
            issue = facts.videoIssue(streamId,start,end,requireAudio).map(ArtifactSourceFacts.RoutedVideoIssue::message).orElse(null);
            if (e!=null && e.conflictingColorSignals()) issue="Container and elementary color signals disagree. Correct the source declarations.";
            if (!geometry) issue = "Display transform is unknown or unsupported. Supply an upright square-pixel master.";
        } else {
            issue = facts.executableStreamIssue(stream.kind(),Optional.of(streamId)).orElse(null);
            if (issue == null && (stream.decodedCoverage() == null || start.compareTo(end) >= 0
                    || stream.decodedCoverage().firstMissing(start,end).isPresent())) issue = "Audio samples are unavailable in this interval.";
        }
        return new Inspection(artifactId,contentDigest,streamId,stream.kind().name(),stream.duration().toString(),
                stream.nativePictureRaster(),stream.displayAspectRatio(),e,true,geometry,issue == null,issue,
                start.toString(),end.toString(),spans.stream().map(s->new Interval(s.start().toString(),s.end().toString())).toList());
    }

    @GetMapping("/representations")
    public View discover(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestParam String contentDigest,@RequestParam String streamId,@RequestParam(defaultValue="EDIT_PROXY_V1") Purpose purpose) {
        var facts = facts(tenantId,projectId,artifactId,contentDigest);
        var stream = stream(facts,streamId);
        var issue = issue(facts,stream);
        var family = family(artifactId,contentDigest,streamId,purpose);
        var latest = history.latest(tenantId,projectId,artifactId,family)
                .flatMap(id->executions.find(tenantId,projectId,id,"media.transcode"));
        if (latest.isPresent()) return view(tenantId,projectId,latest.get(),stream);
        return new View(issue == null ? "ABSENT" : "UNAVAILABLE",issue,artifactId,contentDigest,streamId,purpose.name(),
                0,null,null,null,null,null,null,null,null,playbackStart(stream),null,null);
    }

    @PostMapping("/representations")
    public View create(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestBody Create body) {
        access.requireWrite(tenantId,projectId);
        if (body.purpose()==null || body.generation()<1 || body.generation()>1000000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A versioned purpose and positive generation are required");
        var facts = facts(tenantId,projectId,artifactId,body.contentDigest());
        var stream = stream(facts,body.streamId());
        var issue = issue(facts,stream);
        if (issue != null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,issue);
        var e=stream.evidence();
        var family=family(artifactId,body.contentDigest(),body.streamId(),body.purpose());
        int previous = history.latest(tenantId,projectId,artifactId,family)
                .flatMap(id->executions.find(tenantId,projectId,id,"media.transcode"))
                .map(x->x.plan().request().representation().generation()).orElse(0);
        if (body.generation() > previous+1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Representation generation was skipped");
        int w=e.displayWidth(), h=e.displayHeight();
        RenderRaster raster;
        try {
            int longest=Math.max(w,h);
            int bound=body.purpose()==Purpose.EDIT_PROXY_V1 ? Math.min(480,longest) : longest;
            raster=new RenderRaster(aligned(w,bound,longest),aligned(h,bound,longest));
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Displayed aspect exceeds the supported aligned picture envelope");
        }
        var profile=new SourceRepresentationProfile(body.purpose(),body.generation(),body.streamId(),e.streamIndex(),
                hash(e),w,h,e.displayRotationDegrees(),raster,stream.duration(),
                "bt709".equals(e.matrix()) ? "bt709" : "bt601","pc".equals(e.colorRange()) ? "pc" : "tv");
        var key=family+String.format(Locale.ROOT,"%07d",body.generation());
        var job=executions.submitRepresentation(tenantId,projectId,artifactId,profile,key);
        return view(tenantId,projectId,job,stream);
    }

    @GetMapping("/representations/{executionId}/content")
    public ResponseEntity<byte[]> content(@PathVariable String tenantId,@PathVariable String projectId,
            @PathVariable String artifactId,@PathVariable String executionId) {
        var job=executions.find(tenantId,projectId,executionId,"media.transcode")
                .filter(x->x.plan().request().representation()!=null && artifactId.equals(x.plan().request().source().artifactId().value()))
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Representation unavailable"));
        if (job.artifactId()==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Representation has no committed output");
        var media=contents.readProjectArtifact(new ArtifactProjectScope(tenantId,projectId),new ArtifactId(job.artifactId()));
        if (proofs.proof(new ArtifactProjectScope(tenantId,projectId),new ArtifactId(job.artifactId()),media.digest()).isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Representation clock verification unavailable");
        var bytes=media.bytes();
        return ResponseEntity.ok().contentType(MediaType.valueOf("video/mp4")).contentLength(bytes.length)
                .cacheControl(CacheControl.noStore()).header("X-Artifact-Id",job.artifactId())
                .header("X-Content-Type-Options","nosniff").eTag(media.digest().canonicalValue()).body(bytes);
    }

    private ArtifactSourceFacts facts(String tenant,String project,String source,String digest) {
        access.requireRead(tenant,project);
        return sources.findForRepresentation(tenant,project,new ArtifactId(source),ContentDigest.sha256(digest))
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Pinned original unavailable"));
    }
    private static ArtifactSourceFacts.Stream stream(ArtifactSourceFacts facts,String id) {
        return facts.streams().stream().filter(s->s.streamId().equals(id)).findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Pinned stream unavailable"));
    }
    private static String issue(ArtifactSourceFacts facts,ArtifactSourceFacts.Stream s) {
        if (s.kind()!=ArtifactSourceFacts.Kind.VIDEO || s.stillImage()) return "Use a timed video stream.";
        var selection=facts.executableStreamIssue(s.kind(),Optional.of(s.streamId()));
        if (selection.isPresent()) return selection.get();
        var e=s.evidence();
        if (e==null || e.displayWidth()==null || e.displayHeight()==null || e.displayRotationDegrees()==null)
            return "Display metadata is unsupported or contradictory. Supply a verified upright master.";
        if (e.primaries()!=null && !"bt709".equals(e.primaries()) || e.transfer()!=null && !"bt709".equals(e.transfer())
                || e.matrix()!=null && !java.util.Set.of("bt709","bt470bg","smpte170m").contains(e.matrix()))
            return "This SDR representation profile does not support the declared color space. Use the original.";
        if (e.conflictingColorSignals()) return "Container and elementary color declarations disagree.";
        if (e.samples()==null || e.startPts()==null || e.commonOrigin()==null || s.playbackInterval()==null)
            return "The native presentation clock could not be verified. Use the original for inspection.";
        return null;
    }
    private static int aligned(int value,int bound,int longest) {
        return Math.toIntExact(2L*(((long)value*bound+longest)/(2L*longest)));
    }
    private static String family(String id,String digest,String stream,Purpose purpose) {
        return "source-representation-v1:"+hash(List.of(id,digest,stream,purpose.name()))+":";
    }
    private static String hash(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsBytes(value)));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {throw new IllegalStateException(failure);}
    }
    private static String playbackStart(ArtifactSourceFacts.Stream stream) {
        var e=stream.evidence();
        if (e==null || e.samples()==null || e.commonOrigin()==null || e.nativeTimeBase()==null) return null;
        var tick=e.nativeTimeBase().split("/");
        var zero=e.commonOrigin().split("/");
        var start=new com.example.platform.config.media.SourcePlaybackClock.Fraction(
                java.math.BigInteger.valueOf(e.samples().getFirst().pts()).multiply(new java.math.BigInteger(tick[0])),
                new java.math.BigInteger(tick[1]));
        return start.subtract(new com.example.platform.config.media.SourcePlaybackClock.Fraction(
                new java.math.BigInteger(zero[0]),new java.math.BigInteger(zero[1]))).toString();
    }
    private View view(String tenant,String project,CapabilityExecution job,ArtifactSourceFacts.Stream stream) {
        var request=job.plan().request();
        var profile=request.representation();
        var output=job.artifactId()==null ? Optional.<com.example.platform.artifact.domain.Artifact>empty()
                : artifacts.findProjectArtifact(new ArtifactProjectScope(tenant,project),new ArtifactId(job.artifactId()))
                        .filter(a->a.state()==ArtifactState.AVAILABLE);
        var verification=output.flatMap(a->proofs.proof(new ArtifactProjectScope(tenant,project),a.artifactId(),a.contentDigest()));
        boolean missing=job.artifactId()!=null && verification.isEmpty();
        return new View(missing ? "UNAVAILABLE" : job.state().name(),missing ? "Committed representation is unavailable." : job.failureCode(),
                request.source().artifactId().value(),request.source().contentDigest().canonicalValue(),profile.streamId(),profile.purpose().name(),
                profile.generation(),job.executionId(),job.artifactId(),output.map(a->a.contentDigest().canonicalValue()).orElse(null),
                output.map(a->a.byteLength()).orElse(null),profile.raster().width(),profile.raster().height(),profile.displayWidth(),profile.displayHeight(),playbackStart(stream),profile.originFactsHash(),verification.orElse(null));
    }
}
