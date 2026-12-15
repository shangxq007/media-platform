package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.creative.CreativeProposalService;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.operation.batch.*;
import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-proposals")
public class CreativeProposalController {
    private final CreativeProposalService service;
    private final ProposalConversation conversation;
    public CreativeProposalController(CreativeProposalService service,ProposalConversation conversation) {
        this.service=service; this.conversation=conversation;
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalSave", requiredProperties={"draft"})
    public record Save(CreativeProposalDraft.Origin origin,CreativeProposalDraft draft) {}
    @GetMapping("/context")
    public CreativeProposalService.Discovery discover(@PathVariable String tenant,@PathVariable String project) {
        return service.discover(tenant,project);
    }
    @GetMapping
    public List<CreativeProposalService.Summary> list(@PathVariable String tenant,@PathVariable String project) {
        return service.list(tenant,project);
    }
    @GetMapping("/{id}/versions")
    public List<CreativeProposalService.Version> history(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id) {
        return service.history(tenant,project,id);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeProposalService.Version create(@PathVariable String tenant,@PathVariable String project,@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@io.swagger.v3.oas.annotations.media.Content(schema=@Schema(implementation=Save.class))) @RequestBody String body) {
        var request=CreativeProposalDraft.decode(body,Save.class);
        return service.save(tenant,project,null,0,origin(request),request.draft());
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeProposalService.Version revise(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @RequestHeader("If-Match") String condition,@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@io.swagger.v3.oas.annotations.media.Content(schema=@Schema(implementation=Save.class))) @RequestBody String body) {
        var request=CreativeProposalDraft.decode(body,Save.class);
        return service.save(tenant,project,id,version(condition),origin(request),request.draft());
    }
    @PostMapping("/{id}/versions/{number}/preview")
    public CreativeProposalService.Review preview(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int number) {
        return service.preview(tenant,project,id,number);
    }
    @PostMapping("/{id}/versions/{number}/confirm")
    public BatchCommitResult confirm(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@PathVariable int number,
            @RequestHeader("If-Match") String condition,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestBody(required=false) String body) {
        if (body!=null && !body.isBlank() && !"null".equals(body.strip())) throw new IllegalArgumentException("Confirm the saved version with an empty body");
        return service.confirm(tenant,project,id,number,TimelineBatchOperationController.planDigest(condition));
    }
    @PostMapping("/{id}/close")
    public CreativeProposalService.Outcome close(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,
            @RequestHeader("If-Match") String condition) {
        return service.close(tenant,project,id,version(condition));
    }
    @GetMapping("/{id}/outcome")
    public CreativeProposalService.Outcome outcome(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id) {
        return service.outcome(tenant,project,id);
    }
    @PostMapping("/{id}/undo/preview")
    public BatchPreview undoReview(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id) {
        return service.undoReview(tenant,project,id);
    }
    @PostMapping("/{id}/undo/confirm")
    public BatchCommitResult undo(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID id,@RequestHeader("If-Match") String condition) {
        return service.undo(tenant,project,id,TimelineBatchOperationController.planDigest(condition));
    }
    @PostMapping("/conversation")
    public ProposalConversation.Suggestion suggest(@PathVariable String tenant,@PathVariable String project,@RequestBody ProposalConversation.Prompt input) {
        return conversation.suggest(tenant,project,input);
    }
    private static CreativeProposalDraft.Origin origin(Save input) {
        if (input.origin()==CreativeProposalDraft.Origin.MCP) throw new IllegalArgumentException("MCP origin is assigned by the MCP transport");
        return input.origin()==null ? CreativeProposalDraft.Origin.HTTP : input.origin();
    }
    private static int version(String condition) {
        if (condition==null || !condition.matches("\"[1-9][0-9]{0,8}\"")) throw new IllegalArgumentException("If-Match requires a quoted proposal version");
        return Integer.parseInt(condition.substring(1,condition.length()-1));
    }
    @ExceptionHandler(BatchException.class)
    ResponseEntity<ProblemDetail> rejected(BatchException failure) { return TimelineBatchOperationController.rejection(failure); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,failure.getMessage()));
    }
}
