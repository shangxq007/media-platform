package com.example.platform.web.render;

import com.example.platform.creative.RevisionDesk;
import com.example.platform.creative.TimelineCandidateReview;
import com.example.platform.creative.TimelineCandidateReview.TimelineSelection;
import com.example.platform.creative.RevisionDesk.*;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/revisions")
public class RevisionDeskController {
    private final RevisionDesk desk;

    private final TimelineCandidateReview timeline;

    public RevisionDeskController(RevisionDesk desk, TimelineCandidateReview timeline) {
        this.desk = desk;
        this.timeline = timeline;
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            IllegalArgumentException.class})
    public org.springframework.http.ProblemDetail invalidSelection() {
        var problem = org.springframework.http.ProblemDetail.forStatusAndDetail(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Choose a valid revision, digest and matching edit target.");
        problem.setProperty("code", Problem.INVALID_SELECTION.name());
        return problem;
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

    @GetMapping("/decisions/{key}")
    public RevisionRecord revisionReceipt(@PathVariable String tenant, @PathVariable String project, @PathVariable UUID key) {
        return desk.receipt(tenant, project, key);
    }

    @PostMapping("/decisions/{key}")
    public RevisionRecord decideRevision(@PathVariable String tenant, @PathVariable String project,
            @PathVariable UUID key, @RequestBody RevisionDecision decision) {
        return desk.decide(tenant, project, key, decision);
    }
}
