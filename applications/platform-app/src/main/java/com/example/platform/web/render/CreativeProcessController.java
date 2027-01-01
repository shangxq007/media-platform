package com.example.platform.web.render;

import com.example.platform.creative.CreativeProcess.Control;
import com.example.platform.creative.CreativeProcess.Action;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.creative.CreativeWorkflowCatalog;
import com.example.platform.creative.CreativeProcess;
import com.example.platform.creative.SourceInterest;
import com.example.platform.workflow.CreativeRuns;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-workflows")
public class CreativeProcessController {
    private final CreativeProcess process;
    private final CreativeRuns runs;
    private final CreativeWorkflowCatalog catalog;
    private final TimelineProjectAuthorizationService access;
    public CreativeProcessController(CreativeProcess process, CreativeRuns runs, CreativeWorkflowCatalog catalog,
            TimelineProjectAuthorizationService access) {
        this.process=process; this.runs=runs; this.catalog=catalog; this.access=access;
    }

    @GetMapping("/profile")
    public com.example.platform.workflow.CreativeProfile.Profile profile(
            @PathVariable String tenant,@PathVariable String project) {
        catalog.requireDefinitionRead(tenant, project);
        return com.example.platform.workflow.CreativeProfile.PROFILE;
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
    public CreativeRuns.View start(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=CreativeProcess.Intent.class))) @RequestBody String body){
        var intent=WorkflowPackageController.decode(body,CreativeProcess.Intent.class);
        return process.start(tenant,project,intent);
    }
    @PostMapping("/runs/receipt")
    public CreativeRuns.View receipt(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=CreativeProcess.Intent.class))) @RequestBody String body) {
        return process.receipt(tenant,project,WorkflowPackageController.decode(body,CreativeProcess.Intent.class));
    }
    public record DecisionReceipt(String runId,String stepId,String planDigest,String releaseId,boolean approved,String actorId) {}
    @GetMapping("/runs/{id}/decision")
    public DecisionReceipt decision(@PathVariable String tenant,@PathVariable String project,
            @PathVariable String id,@RequestParam String stepId) {
        var h=process.status(tenant,project,id);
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
    static Control decodeControl(String body) {
        var fields = WorkflowPackageController.decode(body, com.fasterxml.jackson.databind.JsonNode.class);
        if (!fields.path("action").isTextual() || !fields.path("planDigest").isTextual())
            throw new IllegalArgumentException("Explicit decision and plan digest required");
        for (String field : List.of("releaseId", "stepId")) {
            if (fields.hasNonNull(field) && !fields.path(field).isTextual())
                throw new IllegalArgumentException("Text identity required");
        }
        var control = WorkflowPackageController.decode(body, Control.class);
        if (!control.action().name().equals(fields.get("action").textValue()))
            throw new IllegalArgumentException("Explicit decision required");
        return control;
    }

    @PostMapping("/runs/{id}/control")
    public CreativeRuns.View control(@PathVariable String tenant,@PathVariable String project,@PathVariable String id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@io.swagger.v3.oas.annotations.media.Content(schema=@io.swagger.v3.oas.annotations.media.Schema(
                            implementation=Control.class))) @RequestBody String body) {
        var control = decodeControl(body);
        return process.control(tenant, project, id, control);
    }
    @PostMapping("/runs/{id}/handoff")
    public com.example.platform.workflow.CreativeProgress.Transfer handoff(@PathVariable String tenant,@PathVariable String project,@PathVariable String id){
        return process.handoff(tenant,project,id);
    }
}
