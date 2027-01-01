package com.example.platform.web.render;

import com.example.platform.creative.WorkflowPackages;

import static com.example.platform.creative.WorkflowPackages.*;
import com.example.platform.creative.ReviewedContent;
import io.swagger.v3.oas.annotations.media.*;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/creative-workflows/packages")
public class WorkflowPackageController {
    private final WorkflowPackages packages;
    public WorkflowPackageController(WorkflowPackages packages){this.packages=packages;}

    @GetMapping
    public List<PackageFile> list(@PathVariable String tenant,@PathVariable String project) {
        return packages.exports(tenant,project);
    }
    @PostMapping
    public PackageFile publish(@PathVariable String tenant,@PathVariable String project,@RequestBody Publish request) {
        return packages.publish(tenant,project,request);
    }
    @GetMapping("/instances")
    public List<Instance> instances(@PathVariable String tenant,@PathVariable String project) {
        return packages.instances(tenant,project);
    }
    @GetMapping("/instances/{id}/{generation}")
    public Installed receipt(@PathVariable String tenant,@PathVariable String project,
            @PathVariable java.util.UUID id,@PathVariable int generation) {
        return packages.receipt(tenant,project,id,generation);
    }
    @PostMapping("/inspect")
    public Inspection inspect(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=Selection.class)))
            @RequestBody String raw) {
        return packages.inspect(tenant,project,decode(raw,Selection.class));
    }
    @PostMapping("/install")
    public Installed install(@PathVariable String tenant,@PathVariable String project,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(schema=@Schema(implementation=Install.class)))
            @RequestBody String raw) {
        return packages.install(tenant,project,decode(raw,Install.class));
    }
    static <T>T decode(String raw,Class<T> type){
        if(raw.length()>4100000)throw new IllegalArgumentException("Package too large");
        try {
            return ReviewedContent.reader(type)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .without(com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(raw);
        }catch(java.io.IOException invalid){throw new IllegalArgumentException("Invalid closed package contract");}
    }
}
