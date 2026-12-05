package com.example.platform.web.artifact;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.web.render.CameraLibrary;
import com.example.platform.web.render.TimelineProjectAuthorizationService;
import com.example.platform.workflow.run.RunJson;
import com.example.platform.workflow.run.WorkflowRunService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Inspect effective model controls separately from producing an immutable candidate. */
@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/shot-generation")
public class ShotGeneration {
    public enum Modality { IMAGE, VIDEO }
    public enum Framing { APPROXIMATE_FRAMING, EXACT_TRAJECTORY }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationRequest", requiredProperties={"motion","modality","prompt","negative","control","width","height","frames","inputRights"})
    public record Request(CameraPin motion, Modality modality, String prompt, String negative, Framing control,
                          ShotDeliveries.Pin reference, int width, int height, int frames, String inputRights) {
        public Request {
            if (motion==null || modality==null || control==null || prompt==null || prompt.isBlank() || prompt.length()>1800
                    || negative==null || negative.length()>1800 || inputRights==null || inputRights.isBlank() || inputRights.length()>120)
                throw new IllegalArgumentException("Motion, rights, modality and bounded prompt required");
            if (width<128 || width>640 || width%16!=0 || height<128 || height>480 || height%16!=0)
                throw new IllegalArgumentException("Unsupported raster");
            if (modality==Modality.IMAGE && (frames!=1 || reference==null) ||
                    modality==Modality.VIDEO && (reference!=null || !List.of(9,17,25,33,49).contains(frames)))
                throw new IllegalArgumentException("Still generation requires one reference frame; moving generation accepts text only");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationEffective", requiredProperties={"project","modality","cameraManifestDigest","prompt","negative","width","height","frames","control","inputRights"})
    public record Effective(String project, Modality modality, String cameraManifestDigest, String prompt, String negative,
                            String referenceDigest, int width, int height, int frames, Framing control, String inputRights) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationPreview", requiredProperties={"effective","requestDigest","eligible","reason","cameraControl","destination","requestedFrames"})
    public record Preview(Effective effective, String requestDigest, boolean eligible, String reason,
                          String cameraControl, String destination, int requestedFrames) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationAdmission", requiredProperties={"resultId","seed","request"})
    public record Admission(UUID resultId, long seed, Request request) {
        public Admission {
            if (resultId==null || request==null || seed<0 || seed>9007199254740991L) throw new IllegalArgumentException("Result ID and safe integer seed required");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationProduction", requiredProperties={"admission","effective","requestDigest"})
    public record Production(Admission admission, Effective effective, String requestDigest) {}
    public record Grant(String tenant, String project, List<String> requestDigests) {}
    private final CameraLibrary cameras;
    private final TimelineProjectAuthorizationService access;
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final WorkflowRunService runs;
    private final String grants;

    public ShotGeneration(CameraLibrary cameras,TimelineProjectAuthorizationService access,ArtifactProjectAuthorizationPort assets,
                          ArtifactSourceFactsQuery facts,WorkflowRunService runs,
                          @Value("${platform.shot-generation.grant-file:}") String grants) {
        this.cameras=cameras;this.access=access;this.assets=assets;this.facts=facts;this.runs=runs;this.grants=grants;
    }
    private boolean allowed(String tenant,String project,String digest) {
        if (grants.isBlank()) return false;
        try {
            var grant=RunJson.read(Files.readString(Path.of(grants)),Grant.class);
            return tenant.equals(grant.tenant()) && project.equals(grant.project()) && grant.requestDigests().contains(digest);
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }

    @PostMapping("/preview")
    public Preview preview(@PathVariable String tenant,@PathVariable String project,@RequestBody Request request) {
        access.requireRead(tenant,project);
        var camera=cameras.manifest(tenant,project,request.motion());
        if (request.reference()!=null) {
            assets.requireRead(tenant,project);
            var ref=request.reference();
            var original=facts.findForRepresentation(tenant,project,new ArtifactId(ref.artifactId()),ContentDigest.sha256(ref.contentDigest()))
                    .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Reference unavailable"));
            if (original.streams().stream().noneMatch(s->s.streamId().equals(ref.mediaStreamId()) && s.stillImage()))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Select a pinned still image");
        }
        var effective=new Effective(project,request.modality(),camera.manifestDigest(),request.prompt(),request.negative(),
                request.reference()==null?null:request.reference().contentDigest(),request.width(),request.height(),request.frames(),
                request.control(),request.inputRights());
        String digest=RunJson.digest(RunJson.write(List.of(tenant,project,request,effective)));
        boolean legal=request.control()==Framing.APPROXIMATE_FRAMING;
        boolean eligible=legal && allowed(tenant,project,digest);
        return new Preview(effective,digest,eligible,!legal?"Exact trajectory is unsupported":eligible?"Scoped local input grant":"Local input grant unavailable",
                "Camera digest retained in lineage. Pose samples are not transmitted.", "LOCAL",request.frames());
    }
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ShotDeliveries.ShotProductionReceipt start(@PathVariable String tenant,@PathVariable String project,@RequestBody Admission command) {
        access.requireWrite(tenant,project);
        var preview=preview(tenant,project,command.request());
        if (!preview.eligible()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,preview.reason());
        var generation=new Production(command,preview.effective(),preview.requestDigest());
        var input=new ShotDeliveries.Input(null,null,null,preview.effective().cameraManifestDigest(),null,null,
                "GENERATED_"+command.request().modality(),null,null,generation);
        var run=runs.startShotProduction(tenant,project,"generation-"+command.resultId(),RunJson.write(Map.of("shot",input,"localGeneration",true)));
        return new ShotDeliveries.ShotProductionReceipt(run,ShotDeliveries.Admission.ACCEPTED);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public org.springframework.http.ProblemDetail invalid(IllegalArgumentException error) {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,error.getMessage());
    }
}
