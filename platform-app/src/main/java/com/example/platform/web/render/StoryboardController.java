package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.creative.StoryboardUses;
import com.example.platform.creative.StoryboardDraft;
import com.example.platform.creative.StoryboardLibrary;

import java.util.List;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/storyboards")
public class StoryboardController {
    private final StoryboardLibrary boards;
    private final StoryboardUses uses;
    public StoryboardController(StoryboardLibrary boards,StoryboardUses uses) { this.boards=boards; this.uses=uses; }
    @GetMapping("/trace/{revision}")
    public StoryboardUses.Trace trace(@PathVariable String tenant,@PathVariable String project,@PathVariable String revision) {
        return uses.trace(tenant,project,revision);
    }
    @GetMapping("/uses/{revision}")
    public List<StoryboardUses.Use> uses(@PathVariable String tenant,@PathVariable String project,@PathVariable String revision) {
        return uses.at(tenant,project,revision);
    }
    @GetMapping
    public List<StoryboardLibrary.Summary> list(@PathVariable String tenant,@PathVariable String project) {
        return boards.list(tenant,project);
    }
    @GetMapping("/{board}/versions/{version}")
    public StoryboardLibrary.Version read(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID board,@PathVariable int version) {
        return boards.read(tenant,project,board,version);
    }
    @GetMapping("/{board}/versions/{version}/shots/{shot}")
    public StoryboardLibrary.ResolvedShot describe(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID board,
                                                   @PathVariable int version,@PathVariable String shot) {
        return boards.describe(tenant,project,board,version,shot);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StoryboardLibrary.Version create(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=StoryboardDraft.class)))
            @RequestBody String body) {
        return boards.save(tenant,project,null,0,CreativeProposalDraft.decode(body,StoryboardDraft.class));
    }
    @PostMapping("/{board}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public StoryboardLibrary.Version revise(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID board,
            @RequestHeader("If-Match") String condition,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=StoryboardDraft.class)))
            @RequestBody String body) {
        return boards.save(tenant,project,board,version(condition),CreativeProposalDraft.decode(body,StoryboardDraft.class));
    }
    @PostMapping("/{board}/archive")
    public StoryboardLibrary.Summary archive(@PathVariable String tenant,@PathVariable String project,@PathVariable UUID board,
                                             @RequestHeader("If-Match") String condition) {
        return boards.archive(tenant,project,board,version(condition));
    }
    static int version(String condition) {
        if (condition==null || !condition.matches("\"[1-9][0-9]{0,8}\"")) throw new IllegalArgumentException("If-Match requires a quoted version");
        return Integer.parseInt(condition.substring(1,condition.length()-1));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,error.getMessage()));
    }
}
