package com.example.platform.web.render;

import com.example.platform.workflow.run.WorkflowRunService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-workflows")
public class CreativeProcessController {
    private final CreativeProcess process;
    private final WorkflowRunService runs;
    private final CreativeWorkflowCatalog catalog;
    private final TimelineProjectAuthorizationService access;
    public CreativeProcessController(CreativeProcess process, WorkflowRunService runs, CreativeWorkflowCatalog catalog,
            TimelineProjectAuthorizationService access) {
        this.process=process; this.runs=runs; this.catalog=catalog; this.access=access;
    }

    @GetMapping("/profile")
    public com.example.platform.workflow.plan.CreativePorts.Profile profile(
            @PathVariable String tenant,@PathVariable String project) {
        catalog.authorize(tenant,project,null,
                com.example.platform.workflow.authorization.AuthorizationActions.WORKFLOW_DEFINITION_READ);
        return com.example.platform.workflow.plan.CreativePorts.PROFILE;
    }

    @GetMapping("/evidence")
    public List<SourceInterest.Match> evidence(@PathVariable String tenant,@PathVariable String project) {
        return process.evidence(tenant,project);
    }

    @GetMapping("/placements")
    public CreativeProcess.Options placements(@PathVariable String tenant,@PathVariable String project) {
        return process.options(tenant,project,true);
    }

    @GetMapping("/options")
    public CreativeProcess.Options options(@PathVariable String tenant,@PathVariable String project){
        return process.options(tenant,project);
    }
    @PostMapping("/impact")
    public CreativeProcess.Impact impact(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=CreativeProcess.Intent.class))) @RequestBody String body){
        var intent=WorkflowPackageController.decode(body,CreativeProcess.Intent.class);
        return process.impact(tenant,project,intent);
    }
    @PostMapping("/runs")
    public WorkflowRunService.View start(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=CreativeProcess.Intent.class))) @RequestBody String body){
        var intent=WorkflowPackageController.decode(body,CreativeProcess.Intent.class);
        return process.start(tenant,project,intent);
    }
    @PostMapping("/runs/receipt")
    public WorkflowRunService.View receipt(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=CreativeProcess.Intent.class))) @RequestBody String body) {
        return process.receipt(tenant,project,WorkflowPackageController.decode(body,CreativeProcess.Intent.class));
    }
    public record DecisionReceipt(String runId,String stepId,String planDigest,String releaseId,boolean approved,String actorId) {}
    @GetMapping("/runs/{id}/decision")
    public DecisionReceipt decision(@PathVariable String tenant,@PathVariable String project,
            @PathVariable String id,@RequestParam String stepId) {
        var h=catalog.status(tenant,project,id);
        var accepted=runs.decision(tenant,project,id,stepId);
        return new DecisionReceipt(id,stepId,h.run().workflowPlanDigest(),
                accepted.releaseId(),accepted.approved(),accepted.actorId());
    }
    @GetMapping("/runs")
    public List<String> runs(@PathVariable String tenant,@PathVariable String project){
        access.requireRead(tenant,project);
        return runs.recentCreative(tenant,project);
    }
    @GetMapping("/runs/{id}")
    public CreativeProcess.Detail read(@PathVariable String tenant,@PathVariable String project,@PathVariable String id){
        return process.detail(tenant,project,id);
    }
    public enum Action { PAUSE, RESUME, CANCEL, APPROVE, REJECT }
    public record Control(Action action,String planDigest,String stepId,String releaseId) {}
    @PostMapping("/runs/{id}/control")
    public WorkflowRunService.View control(@PathVariable String tenant,@PathVariable String project,@PathVariable String id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=Control.class))) @RequestBody String body) {
        var control=WorkflowPackageController.decode(body,Control.class);
        if(control.action()==null)throw new IllegalArgumentException("Explicit decision required");
        var h=catalog.status(tenant,project,id);
        if(!h.run().workflowPlanDigest().equals(control.planDigest())) throw new IllegalArgumentException("Wrong run version");
        // A previous release remains readable. A first approval must still be admissible.
        if (control.action()==Action.APPROVE && h.pending().contains(control.stepId())) {
            var intent = process.detail(tenant,project,id).intent();
            if (intent.composed()) process.impact(tenant,project,intent);
        }
        return switch(control.action()){
            case PAUSE,RESUME -> runs.pause(tenant,project,id,control.action()==Action.PAUSE);
            case CANCEL -> runs.cancel(tenant,id);
            case APPROVE,REJECT -> runs.releaseChecked(tenant,id,control.stepId(),control.releaseId(),control.action()==Action.APPROVE,control.planDigest());
        };
    }
    @PostMapping("/runs/{id}/handoff")
    public CreativeProcess.Transfer handoff(@PathVariable String tenant,@PathVariable String project,@PathVariable String id){
        return process.handoff(tenant,project,id);
    }
}
