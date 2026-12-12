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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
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
                          ShotDeliveries.Pin reference, int width, int height, int frames, String inputRights, Long seed) {
        public Request(CameraPin motion, Modality modality, String prompt, String negative, Framing control,
                       ShotDeliveries.Pin reference, int width, int height, int frames, String inputRights) {
            this(motion, modality, prompt, negative, control, reference, width, height, frames, inputRights, null);
        }
        public Request {
            if (motion==null || modality==null || control==null || prompt==null || prompt.isBlank() || prompt.length()>1800
                    || negative==null || negative.length()>1800 || inputRights==null || inputRights.isBlank() || inputRights.length()>120)
                throw new IllegalArgumentException("Motion, rights, modality and bounded prompt required");
            if (seed != null && (seed < 0 || seed > 9007199254740991L)) throw new IllegalArgumentException("Seed must be a non-negative safe integer");
            if (width<128 || width>640 || width%16!=0 || height<128 || height>480 || height%16!=0)
                throw new IllegalArgumentException("Unsupported raster");
            if (modality==Modality.IMAGE && (frames!=1 || reference==null) ||
                    modality==Modality.VIDEO && (reference!=null || !List.of(9,17,25,33,49).contains(frames)))
                throw new IllegalArgumentException("Still generation requires one reference frame; moving generation accepts text only");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationEffective", requiredProperties={"project","modality","cameraManifestDigest","prompt","negative","width","height","frames","control","inputRights","authorizationExpiresAt"})
    public record Effective(String project, Modality modality, String cameraManifestDigest, String prompt, String negative,
                            String referenceDigest, int width, int height, int frames, Framing control, String inputRights,
                            String executionProfileDigest,String authorizationExpiresAt) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationPreview", requiredProperties={"effective","requestDigest","eligible","reason","cameraControl","destination","requestedFrames","capabilityVersion","maxOutputBytes","estimatedExternalCostCents","maximumAttempts"})
    public record Preview(Effective effective, String requestDigest, boolean eligible, String reason,
                          String cameraControl, String destination, int requestedFrames, Long seed,
                          String capabilityVersion, String profileDigest, long maxOutputBytes,
                          long estimatedExternalCostCents, int maximumAttempts) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationAdmission", requiredProperties={"resultId","seed","request"})
    public record Admission(UUID resultId, long seed, Request request) {
        public Admission {
            if (resultId==null || request==null || seed<0 || seed>9007199254740991L) throw new IllegalArgumentException("Result ID and safe integer seed required");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationProduction", requiredProperties={"admission","effective","requestDigest"})
    public record Production(Admission admission, Effective effective, String requestDigest,
                             String capabilityVersion, String profileDigest, String dispatchDomainDigest,
                             String budgetDigest, int maximumAttempts, String workflowDigest,
                             Map<String,String> modelIds, Map<String,String> modelFiles,
                             Map<String,String> weightDigests, long maxOutputBytes,
                             long estimatedExternalCostCents) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="ShotGenerationDeliveryEvidence", requiredProperties={"admission","effective","requestDigest"})
    public record PublicProduction(Admission admission, Effective effective, String requestDigest,
                                   String capabilityVersion, String profileDigest, int maximumAttempts) {
        static PublicProduction from(Production p) {
            return new PublicProduction(p.admission(),p.effective(),p.requestDigest(),p.capabilityVersion(),p.profileDigest(),p.maximumAttempts());
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record Profile(String capabilityVersion, String workflowDigest, Map<String,String> weightDigests,
                          Map<String,String> modelIds, Map<String,String> modelFiles,
                          String dispatchDomainDigest, String budgetDigest, List<String> controls,
                          int maximumAttempts, long maxOutputBytes, long estimatedExternalCostCents) {
        public Profile {
            if (capabilityVersion==null || !capabilityVersion.matches("[a-z][a-z0-9.-]{1,79}/v[1-9][0-9]*")
                    || workflowDigest==null || !workflowDigest.matches("[0-9a-f]{64}")
                    || dispatchDomainDigest==null || !dispatchDomainDigest.matches("[0-9a-f]{64}")
                    || budgetDigest==null || !budgetDigest.matches("[0-9a-f]{64}")
                    || weightDigests==null || weightDigests.isEmpty()
                    || weightDigests.values().stream().anyMatch(v->v==null||!v.matches("[0-9a-f]{64}"))
                    || modelIds==null || !modelIds.keySet().equals(weightDigests.keySet())
                    || modelFiles==null || !modelFiles.keySet().equals(weightDigests.keySet())
                    || modelIds.values().stream().anyMatch(v->v==null||!v.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}"))
                    || modelFiles.values().stream().anyMatch(v->v==null||!v.matches("[A-Za-z0-9][A-Za-z0-9._ -]{0,254}"))
                    || controls==null || controls.isEmpty() || maximumAttempts<1 || maxOutputBytes<1
                    || maxOutputBytes>1_073_741_824L/maximumAttempts
                    || estimatedExternalCostCents<0) throw new IllegalArgumentException("Invalid authorized generation profile");
            weightDigests=Map.copyOf(weightDigests);
            modelIds=Map.copyOf(modelIds);
            modelFiles=Map.copyOf(modelFiles);
            controls=controls.stream().sorted().distinct().toList();
        }
        public String digest() {
            return RunJson.digest(RunJson.write(List.of(capabilityVersion,workflowDigest,
                    new TreeMap<>(weightDigests),new TreeMap<>(modelIds),new TreeMap<>(modelFiles),
                    dispatchDomainDigest,budgetDigest,controls,
                    maximumAttempts,maxOutputBytes,estimatedExternalCostCents)));
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record Grant(String tenant, String project, boolean enabled, Instant expiresAt, List<String> requestDigests,
                        Map<Modality,Profile> profiles) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record WorkerClaim(String requestDigest,String profileDigest,String dispatchDomainDigest,String modality) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record WorkerRefusal(String requestDigest, String profileDigest, String dispatchDomainDigest,
                                UUID providerJobId, ShotGenerationExecutionRegistry.Refusal reason) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record WorkerOutcome(String profileDigest,String dispatchDomainDigest,UUID providerJobId,String state) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record WorkerPublish(String profileDigest,String dispatchDomainDigest,String deliveryDigest,
                                long deliveryBytes,String artifactId,String mediaStreamId) {}
    @io.swagger.v3.oas.annotations.media.Schema(hidden=true)
    public record WorkerDispatch(String resultId,String requestDigest,String profileDigest,String dispatchDomainDigest,
                                 String providerJobId,String state,boolean submitAllowed,boolean cancellationWon,
                                 boolean providerContactMayHaveStarted) {}
    private final CameraLibrary cameras;
    private final TimelineProjectAuthorizationService access;
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final WorkflowRunService runs;
    private final ShotGenerationExecutionRegistry executions;
    private final String grants;
    private final String workerKeyFile;

    public ShotGeneration(CameraLibrary cameras,TimelineProjectAuthorizationService access,ArtifactProjectAuthorizationPort assets,
                          ArtifactSourceFactsQuery facts,WorkflowRunService runs,ShotGenerationExecutionRegistry executions,
                          @Value("${platform.shot-generation.grant-file:}") String grants,
                          @Value("${platform.shot-generation.worker-key-file:}") String workerKeyFile) {
        this.cameras=cameras;this.access=access;this.assets=assets;this.facts=facts;this.runs=runs;
        this.executions=executions;this.grants=grants;this.workerKeyFile=workerKeyFile;
    }
    private Grant grant(String tenant,String project) {
        if (grants.isBlank()) return null;
        try {
            var grant=RunJson.read(Files.readString(Path.of(grants)),Grant.class);
            if (!grant.enabled() || !tenant.equals(grant.tenant()) || !project.equals(grant.project())
                    || grant.expiresAt()==null || !grant.expiresAt().isAfter(Instant.now())
                    || grant.profiles()==null || grant.profiles().isEmpty()) return null;
            for (var entry:grant.profiles().entrySet()) {
                var expected=entry.getKey()==Modality.IMAGE?java.util.Set.of("checkpoint"):
                        java.util.Set.of("diffusion","encoder","vae");
                if (entry.getValue()==null || !entry.getValue().weightDigests().keySet().equals(expected)) return null;
            }
            return grant;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    @PostMapping("/preview")
    public Preview preview(@PathVariable String tenant,@PathVariable String project,@RequestBody Request request) {
        access.requireRead(tenant,project);
        return resolvePreview(tenant,project,request,grant(tenant,project));
    }

    private Preview resolvePreview(String tenant,String project,Request request,Grant grant) {
        var camera=cameras.manifest(tenant,project,request.motion());
        if (request.reference()!=null) {
            assets.requireRead(tenant,project);
            var ref=request.reference();
            var original=facts.findForRepresentation(tenant,project,new ArtifactId(ref.artifactId()),ContentDigest.sha256(ref.contentDigest()))
                    .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Reference unavailable"));
            if (original.streams().stream().noneMatch(s->s.streamId().equals(ref.mediaStreamId()) && s.stillImage()))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Select a pinned still image");
        }
        var profile=grant==null?null:grant.profiles()==null?null:grant.profiles().get(request.modality());
        String profileDigest=profile==null?null:profile.digest();
        var effective=new Effective(project,request.modality(),camera.manifestDigest(),request.prompt(),request.negative(),
                request.reference()==null?null:request.reference().contentDigest(),request.width(),request.height(),request.frames(),
                request.control(),request.inputRights(),profileDigest,grant==null?null:grant.expiresAt().toString());
        String digest=requestDigest(tenant,project,request,effective,profileDigest);
        boolean legal=request.control()==Framing.APPROXIMATE_FRAMING;
        boolean authorized=profile!=null && grant.requestDigests()!=null && grant.requestDigests().contains(digest)
                && profile.controls().contains(request.control().name());
        boolean eligible=legal && authorized;
        return new Preview(effective,digest,eligible,!legal?"Exact trajectory is unsupported":eligible?"Scoped local input grant":profile==null?"Authorized execution profile unavailable":"Local input grant unavailable",
                "Camera digest retained in lineage. Pose samples are not transmitted.", "LOCAL",request.frames(),request.seed(),
                profile==null?null:profile.capabilityVersion(),profileDigest,profile==null?0:profile.maxOutputBytes(),
                profile==null?0:profile.estimatedExternalCostCents(),profile==null?0:profile.maximumAttempts());
    }

    static String requestDigest(String tenant,String project,Request request,Effective effective,String profileDigest) {
        return RunJson.digest(RunJson.write(java.util.Arrays.asList(tenant,project,request,effective,profileDigest)));
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public ShotDeliveries.ShotProductionReceipt start(@PathVariable String tenant,@PathVariable String project,@RequestBody Admission command,
            @RequestHeader(value="If-Match",required=false) String reviewed) {
        access.requireWrite(tenant,project);
        if (command.request().seed()==null || command.request().seed()!=command.seed())
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Seed must match the reviewed preview");
        var grant=grant(tenant,project);
        var preview=resolvePreview(tenant,project,command.request(),grant);
        if (!preview.eligible()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,preview.reason());
        requireReviewedDigest(reviewed,preview.requestDigest());
        var profile=grant.profiles().get(command.request().modality());
        var generation=new Production(command,preview.effective(),preview.requestDigest(),profile.capabilityVersion(),
                preview.profileDigest(),profile.dispatchDomainDigest(),profile.budgetDigest(),profile.maximumAttempts(),
                profile.workflowDigest(),profile.modelIds(),profile.modelFiles(),profile.weightDigests(),
                profile.maxOutputBytes(),profile.estimatedExternalCostCents());
        var input=new ShotDeliveries.RunInput(null,null,null,preview.effective().cameraManifestDigest(),null,null,
                "GENERATED_"+command.request().modality(),null,null,generation);
        var run=runs.startShotProduction(tenant,project,"generation-"+command.resultId(),RunJson.write(Map.of("shot",input,"localGeneration",true)));
        executions.admit(new ShotGenerationExecutionRegistry.Admission(tenant,project,command.resultId(),run,
                preview.requestDigest(),preview.profileDigest(),profile.dispatchDomainDigest(),profile.budgetDigest(),
                profile.maximumAttempts(),profile.maxOutputBytes(),command.request().modality()),profile.capabilityVersion());
        return new ShotDeliveries.ShotProductionReceipt(run,ShotDeliveries.Admission.ACCEPTED);
    }

    static void requireReviewedDigest(String ifMatch,String currentDigest) {
        if (ifMatch==null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED,"Preview this generation before starting it");
        if (!("\""+currentDigest+"\"").equals(ifMatch))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"Generation inputs or execution terms changed. Review the current preview");
    }

    @GetMapping("/results/{resultId}")
    public ShotGenerationExecutionRegistry.PublicStatus status(@PathVariable String tenant,@PathVariable String project,
                                                                @PathVariable UUID resultId) {
        access.requireRead(tenant,project);
        return executions.status(tenant,project,resultId,"creative.generation/v1");
    }

    @PostMapping("/results/{resultId}/cancel")
    @Transactional
    public ShotGenerationExecutionRegistry.PublicStatus cancel(@PathVariable String tenant,@PathVariable String project,
                                                                @PathVariable UUID resultId) {
        access.requireWrite(tenant,project);
        var runId=executions.runId(tenant,project,resultId)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if (executions.requestCancellation(tenant,project,resultId)) runs.cancel(tenant,runId);
        return executions.status(tenant,project,resultId,"creative.generation/v1");
    }

    @PostMapping("/results/{resultId}/worker/dispatch")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch dispatch(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerClaim claim) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.forWorker(tenant,project,resultId)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if (!row.requestDigest().equals(claim.requestDigest()) || !row.profileDigest().equals(claim.profileDigest())
                || !row.dispatchDomainDigest().equals(claim.dispatchDomainDigest()) || !row.modality().equals(claim.modality()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Worker request differs from the admitted profile");
        if (!row.cancellationRequested() && List.of("ADMITTED","DISPATCHING").contains(row.state()))
            revalidate(tenant,project,row);
        var reserved=executions.reserveDispatch(tenant,project,resultId,claim.requestDigest(),claim.profileDigest(),claim.dispatchDomainDigest());
        return new WorkerDispatch(resultId.toString(),claim.requestDigest(),claim.profileDigest(),claim.dispatchDomainDigest(),
                reserved.providerJobId().toString(),reserved.state(),reserved.submitAllowed(),reserved.cancellationWon(),reserved.providerContactMayHaveStarted());
    }

    @PostMapping("/results/{resultId}/worker/contact")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch contact(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,
            @RequestHeader("X-Contact-Owner-Digest") String ownerDigest, @RequestBody WorkerClaim claim) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.forWorker(tenant,project,resultId)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if (!row.requestDigest().equals(claim.requestDigest()) || !row.profileDigest().equals(claim.profileDigest())
                || !row.dispatchDomainDigest().equals(claim.dispatchDomainDigest()) || !row.modality().equals(claim.modality()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Worker request differs from the admitted profile");
        if (!row.cancellationRequested() && row.state().equals("DISPATCHING"))
            revalidate(tenant,project,row);
        var reserved=executions.reserveProviderContact(tenant,project,resultId,claim.requestDigest(),
                claim.profileDigest(),claim.dispatchDomainDigest(),ownerDigest);
        return new WorkerDispatch(resultId.toString(),claim.requestDigest(),claim.profileDigest(),claim.dispatchDomainDigest(),
                reserved.providerJobId().toString(),reserved.state(),reserved.submitAllowed(),reserved.cancellationWon(),reserved.providerContactMayHaveStarted());
    }

    @PostMapping("/results/{resultId}/worker/non-start")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch nonStart(@PathVariable String tenant, @PathVariable String project,
            @PathVariable UUID resultId, @RequestHeader("X-Generation-Worker-Key") String key,
            @RequestHeader("X-Contact-Proof") String proof, @RequestBody WorkerRefusal refusal) {
        access.requireWrite(tenant,project);
        requireWorkerKey(key);
        // Revocation blocks new work but cannot erase proof of an already refused request.
        var row = executions.refuseContact(tenant, project, resultId, refusal.requestDigest(),
                refusal.profileDigest(), refusal.dispatchDomainDigest(), refusal.providerJobId(), proof, refusal.reason());
        return workerDispatch(row, false, row.cancellationRequested());
    }

    @PostMapping("/results/{resultId}/worker/cancel")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public ShotGenerationExecutionRegistry.PublicStatus workerCancelled(@PathVariable String tenant,@PathVariable String project,
            @PathVariable UUID resultId,@RequestHeader("X-Generation-Worker-Key") String key) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        executions.requestCancellation(tenant,project,resultId);
        return executions.status(tenant,project,resultId,"creative.generation/v1");
    }

    @PostMapping("/results/{resultId}/worker/accepted")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch accepted(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerOutcome outcome) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.accepted(tenant,project,resultId,outcome.profileDigest(),outcome.dispatchDomainDigest(),outcome.providerJobId());
        return workerDispatch(row,false,false);
    }

    @PostMapping("/results/{resultId}/worker/outcome")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch outcome(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerOutcome outcome) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.outcome(tenant,project,resultId,outcome.profileDigest(),outcome.dispatchDomainDigest(),
                outcome.providerJobId(),outcome.state());
        return workerDispatch(row,false,false);
    }

    @PostMapping("/results/{resultId}/worker/publish-reservation")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public Map<String,Boolean> reservePublication(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerPublish publication) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.forWorker(tenant,project,resultId)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if (!row.profileDigest().equals(publication.profileDigest())
                || !row.dispatchDomainDigest().equals(publication.dispatchDomainDigest()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Worker profile differs from the admitted profile");
        revalidate(tenant,project,row);
        return Map.of("allowed",executions.reservePublication(tenant,project,resultId,
                publication.profileDigest(),publication.dispatchDomainDigest(),publication.deliveryDigest(),publication.deliveryBytes()));
    }

    @PostMapping("/results/{resultId}/worker/published")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public WorkerDispatch published(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID resultId,
            @RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerPublish publication) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.published(tenant,project,resultId,publication.profileDigest(),
                publication.dispatchDomainDigest(),publication.deliveryDigest(),publication.deliveryBytes(),
                publication.artifactId(),publication.mediaStreamId());
        return workerDispatch(row,false,false);
    }

    @PostMapping("/results/{resultId}/worker/published-delivery")
    @io.swagger.v3.oas.annotations.Operation(hidden=true)
    public ShotGenerationExecutionRegistry.PublishedDelivery publishedDelivery(@PathVariable String tenant,@PathVariable String project,
            @PathVariable UUID resultId,@RequestHeader("X-Generation-Worker-Key") String key,@RequestBody WorkerClaim claim) {
        access.requireWrite(tenant,project);requireWorkerKey(key);
        var row=executions.forWorker(tenant,project,resultId)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation result not found"));
        if(!row.requestDigest().equals(claim.requestDigest())||!row.profileDigest().equals(claim.profileDigest())
                ||!row.dispatchDomainDigest().equals(claim.dispatchDomainDigest()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Worker does not match the published result identity");
        return executions.publishedDelivery(tenant,project,resultId);
    }

    private WorkerDispatch workerDispatch(ShotGenerationExecutionRegistry.WorkerStatus row,boolean submit,boolean cancelled) {
        return new WorkerDispatch(row.resultId().toString(),row.requestDigest(),row.profileDigest(),
                row.dispatchDomainDigest(),row.providerJobId().toString(),row.state(),submit,cancelled,row.providerContactMayHaveStarted());
    }

    private Production revalidate(String tenant,String project,ShotGenerationExecutionRegistry.WorkerStatus row) {
        var runsForResult=runs.shotDeliveries(tenant,project,row.runId());
        var shotRun=runsForResult.stream().filter(r->r.id().equals(row.runId())).findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Generation run unavailable"));
        try {
            var generation=ShotDeliveries.storedInput(shotRun).generation();
            var preview=preview(tenant,project,generation.admission().request());
            if (!preview.eligible() || !preview.requestDigest().equals(row.requestDigest())
                    || !preview.profileDigest().equals(row.profileDigest())
                    || !generation.dispatchDomainDigest().equals(row.dispatchDomainDigest()))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Reviewed generation inputs, profile or grant changed");
            return generation;
        } catch (ResponseStatusException denied) {
            throw denied;
        } catch (RuntimeException invalid) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Generation run no longer has a valid reviewed input");
        }
    }

    private void requireWorkerKey(String actual) {
        if (workerKeyFile.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Generation Worker is not configured");
        try {
            byte[] expected=Files.readAllBytes(Path.of(workerKeyFile));
            byte[] received=actual.getBytes(StandardCharsets.UTF_8);
            if (expected.length<32 || !MessageDigest.isEqual(expected,received))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Generation Worker authorization failed");
        } catch (IOException invalid) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Generation Worker is not configured");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public org.springframework.http.ProblemDetail invalid(IllegalArgumentException error) {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,error.getMessage());
    }
}
