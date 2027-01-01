package com.example.platform.web.render;

import com.example.platform.creative.SourceInterest;
import com.example.platform.artifact.contract.CreativeAsset;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/source-interest")
public class SourceInterestController {
    private final SourceInterest library;
    public SourceInterestController(SourceInterest library) { this.library = library; }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestSave", requiredProperties={"mark"})
    public record Save(CreativeAsset.Pin prior, SourceInterest.Mark mark) {
        public Save {
            if (mark == null) throw new IllegalArgumentException("A source mark is required");
        }
    }
    @GetMapping
    public List<SourceInterest.Match> search(@PathVariable String tenant, @PathVariable String project,
                                             @RequestParam(defaultValue="") String query) {
        return library.search(tenant,project,query);
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeAsset.Pin save(@PathVariable String tenant,@PathVariable String project,
                                            @PathVariable UUID id,@RequestBody Save request) {
        return library.save(tenant,project,id,request.prior(),request.mark());
    }
    @DeleteMapping("/{id}")
    public CreativeAsset.Pin remove(@PathVariable String tenant, @PathVariable String project,
                                              @PathVariable UUID id, @RequestParam int version, @RequestParam String digest) {
        return library.remove(tenant, project, new CreativeAsset.Pin(id, version, digest));
    }

    @GetMapping("/{id}/versions/{version}")
    public SourceInterest.Mark read(@PathVariable String tenant,@PathVariable String project,
                                    @PathVariable UUID id,@PathVariable int version,@RequestParam String digest) {
        return library.read(tenant,project,new CreativeAsset.Pin(id,version,digest));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public org.springframework.http.ProblemDetail invalid(IllegalArgumentException error) {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,error.getMessage());
    }
}
