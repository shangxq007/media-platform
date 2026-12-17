package com.example.platform.web.render;

import com.example.platform.creative.RevisionDesk;
import com.example.platform.creative.TimelineCandidateReview;
import com.example.platform.creative.TimelineCandidateReview.TimelineSelection;
import com.example.platform.creative.RevisionDesk.*;
import java.util.UUID;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.media.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

@RestController
@ApiResponses({
    @ApiResponse(responseCode="400",description="Invalid choice",content=@Content(schema=@Schema(implementation=RevisionDeskController.RevisionFailure.class))),
    @ApiResponse(responseCode="403",description="Forbidden",content=@Content(schema=@Schema(implementation=RevisionDeskController.RevisionFailure.class))),
    @ApiResponse(responseCode="404",description="Missing snapshot or receipt",content=@Content(schema=@Schema(implementation=RevisionDeskController.RevisionFailure.class))),
    @ApiResponse(responseCode="409",description="Decision conflict",content=@Content(schema=@Schema(implementation=RevisionDeskController.RevisionFailure.class)))
})
@RequestMapping("/api/tenants/{tenant}/projects/{project}/revisions")
public class RevisionDeskController {
    private final RevisionDesk desk;

    private final TimelineCandidateReview timeline;

    public RevisionDeskController(RevisionDesk desk, TimelineCandidateReview timeline) {
        this.desk = desk;
        this.timeline = timeline;
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class})
    public ResponseEntity<RevisionFailure> invalidSelection() {
        return ResponseEntity.badRequest().body(new RevisionFailure(400,Problem.INVALID_SELECTION.name()));
    }

    public record RevisionFailure(int status, String code) {}

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<RevisionFailure> refusal(ResponseStatusException failure) {
        var status = failure.getStatusCode();
        var code = java.util.Arrays.stream(Problem.values()).map(Enum::name)
                .filter(name -> name.equals(failure.getReason())).findFirst().orElse("HTTP_" + status.value());
        return ResponseEntity.status(status).body(new RevisionFailure(status.value(),code));
    }

    @PostMapping("/preview")
    public RevisionPreview previewDecision(@PathVariable String tenant, @PathVariable String project,
            @RequestBody RevisionDecision decision) {
        return desk.preview(tenant,project,decision);
    }

    @GetMapping("/timeline/rejection")
    public boolean rejectedSnapshot(@PathVariable String tenant, @PathVariable String project,
            @RequestParam String revision, @RequestParam String digest) {
        return timeline.rejected(tenant,project,new TimelineSelection(revision,digest));
    }

    @PostMapping("/timeline/rejection")
    public boolean rejectSnapshot(@PathVariable String tenant, @PathVariable String project,
            @RequestBody TimelineSelection selection) {
        return timeline.reject(tenant,project,selection);
    }

    @GetMapping("/{domain}/{id}/history")
    public RevisionView creativeHistory(@PathVariable String tenant, @PathVariable String project,
            @PathVariable Domain domain, @PathVariable UUID id, @RequestParam(defaultValue="1") int selected) {
        return desk.history(tenant, project, domain, id, selected);
    }

    @PostMapping("/decisions/{key}/resolve")
    public OperationResolution resolveRevision(@PathVariable String tenant,@PathVariable String project,
            @PathVariable UUID key,@RequestBody ResolutionTarget target) {
        return desk.resolve(tenant,project,new Operation(key),target);
    }

    @GetMapping("/decisions/{key}")
    public RevisionRecord revisionReceipt(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID key) {
        return desk.receipt(tenant, project, new Operation(key));
    }

    @PostMapping("/decisions/{key}")
    public RevisionRecord decideRevision(@PathVariable String tenant, @PathVariable String project,
            @PathVariable UUID key, @RequestBody RevisionConfirmation decision) {
        return desk.decide(tenant, project, new Operation(key), decision);
    }
}
