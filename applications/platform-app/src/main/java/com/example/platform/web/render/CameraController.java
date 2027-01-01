package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.creative.StoryboardLibrary;
import com.example.platform.creative.CameraLibrary;
import com.example.platform.artifact.contract.CameraMotion.CameraPin;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/camera-assets")
public class CameraController {
    private final CameraLibrary cameras;
    private final StoryboardLibrary boards;
    public CameraController(CameraLibrary cameras,StoryboardLibrary boards) { this.cameras=cameras; this.boards=boards; }
    @GetMapping
    public List<CameraLibrary.Summary> list(@PathVariable String tenant,@PathVariable String project) {
        return cameras.list(tenant,project);
    }
    @GetMapping("/{id}/versions/{version}")
    public CameraLibrary.Asset read(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int version) {
        return cameras.read(tenant,project,id,version);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CameraLibrary.Asset create(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=CameraLibrary.Definition.class)))
            @RequestBody String body) {
        return cameras.save(tenant,project,null,0,CreativeProposalDraft.decodeCamera(body));
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CameraLibrary.Asset revise(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @RequestHeader("If-Match") String condition,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=CameraLibrary.Definition.class)))
            @RequestBody String body) {
        return cameras.save(tenant,project,id,StoryboardController.version(condition),CreativeProposalDraft.decodeCamera(body));
    }
    @PostMapping("/{id}/archive")
    public CameraLibrary.Asset archive(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
                                      @RequestHeader("If-Match") String condition) {
        return cameras.archive(tenant,project,id,StoryboardController.version(condition));
    }
    @GetMapping("/{id}/versions/{version}/manifest")
    public CameraLibrary.Manifest manifest(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int version,@RequestParam String digest) {
        return cameras.manifest(tenant,project,new CameraPin(id,version,digest));
    }
    @GetMapping("/{id}/versions/{version}/sample")
    public CameraLibrary.Evaluation sample(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int version,@RequestParam String digest,@RequestParam String time) {
        return cameras.sample(tenant,project,new CameraPin(id,version,digest),time);
    }
    public record DraftSample(CameraLibrary.Definition definition,String time) {}
    @PostMapping("/sample-draft")
    public com.example.platform.artifact.contract.CameraMotion.CameraSample sampleDraft(@PathVariable String tenant,@PathVariable String project,@RequestBody DraftSample request) {
        if(request.definition()==null || request.definition().shotMotion()==null) throw new IllegalArgumentException("shotMotion is required");
        var motion=request.definition().shotMotion();
        var setup=cameras.pinned(tenant,project,motion.setup(),CameraLibrary.Kind.CAMERA_SETUP).definition().cameraSetup();
        return com.example.platform.artifact.contract.CameraMotion.sample(setup,motion,request.time());
    }
    @GetMapping("/{id}/versions/{version}/impact")
    public CameraLibrary.Impact impact(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int version,@RequestParam String digest) {
        return boards.cameraImpact(tenant,project,new CameraPin(id,version,digest));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,error.getMessage()));
    }
}
