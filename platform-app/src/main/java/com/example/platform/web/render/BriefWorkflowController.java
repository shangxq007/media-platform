package com.example.platform.web.render;

import com.example.platform.creative.BriefWorkflow;
import com.example.platform.creative.BriefWorkflow.*;
import com.example.platform.creative.ProjectCreativeVersions.Entry;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-workflows/briefs")
public class BriefWorkflowController {
    private final BriefWorkflow briefs;

    public BriefWorkflowController(BriefWorkflow briefs) {
        this.briefs=briefs;
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail invalidBriefInput() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "Check the template selection, title and ordered facts. Provide two to eight nonempty entries.");
    }

    @GetMapping("/templates")
    public List<Publication> briefTemplates(@PathVariable String tenant,@PathVariable String project){
        return briefs.templates(tenant,project);
    }
    @PostMapping("/templates")
    public Publication publishBrief(@PathVariable String tenant,@PathVariable String project,@RequestBody BriefTemplate template){
        return briefs.publish(tenant,project,template);
    }
    @PostMapping
    public BriefRun launchBrief(@PathVariable String tenant,@PathVariable String project,@RequestBody Assignment assignment){
        return briefs.start(tenant,project,assignment);
    }
    @GetMapping
    public List<Entry> projectBriefs(@PathVariable String tenant,@PathVariable String project){
        return briefs.runs(tenant,project);
    }
    @GetMapping("/{key}")
    public Overview readBrief(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID key){
        return briefs.open(tenant,project,key);
    }
    @PostMapping("/preview")
    public Proposal previewBranch(@PathVariable String tenant,@PathVariable String project,@RequestBody Selection selection){
        return briefs.preview(tenant,project,selection);
    }
    @GetMapping("/{key}/review/{output}")
    public Recovery reviewedDecision(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID key,
                                     @PathVariable Output output,@RequestParam(required=false) UUID operation){
        return briefs.recover(tenant,project,key,output,operation);
    }
    @PostMapping("/review")
    public void preserveReview(@PathVariable String tenant,@PathVariable String project,@RequestBody Choice choice){
        briefs.prepare(tenant,project,choice);
    }
    @PostMapping("/decisions")
    public Decision decideBranch(@PathVariable String tenant,@PathVariable String project,@RequestBody Choice choice){
        return briefs.decide(tenant,project,choice);
    }
}
