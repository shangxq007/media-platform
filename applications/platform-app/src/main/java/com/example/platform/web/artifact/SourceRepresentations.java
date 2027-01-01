package com.example.platform.web.artifact;

import com.example.platform.config.mediaexecution.RepresentationService;
import com.example.platform.config.mediaexecution.RepresentationService.*;
import com.example.platform.execution.planning.SourceRepresentationProfile.Purpose;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** Project-scoped source inspection and technical representations; all writes are formal Artifact capabilities. */
@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/source-media/{artifactId}")
public class SourceRepresentations {
    private final RepresentationService service;

    public SourceRepresentations(RepresentationService service) {
        this.service = service;
    }

    @GetMapping("/inspection")
    public Inspection inspect(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestParam String contentDigest,@RequestParam String streamId,@RequestParam(required=false) String from,
            @RequestParam(required=false) String to,@RequestParam(defaultValue="false") boolean requireAudio) {
        return service.inspect(tenantId,projectId,artifactId,contentDigest,streamId,from,to,requireAudio);
    }

    @GetMapping("/representations")
    public View discover(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestParam String contentDigest,@RequestParam String streamId,@RequestParam(defaultValue="EDIT_PROXY_V1") Purpose purpose) {
        return service.discover(tenantId,projectId,artifactId,contentDigest,streamId,purpose);
    }

    @PostMapping("/representations")
    public View create(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String artifactId,
            @RequestBody Create body) {
        return service.create(tenantId,projectId,artifactId,body);
    }

    @GetMapping("/representations/{executionId}/content")
    public ResponseEntity<byte[]> content(@PathVariable String tenantId,@PathVariable String projectId,
            @PathVariable String artifactId,@PathVariable String executionId) {
        var media = service.content(tenantId,projectId,artifactId,executionId);
        var bytes = media.bytes();
        return ResponseEntity.ok().contentType(MediaType.valueOf("video/mp4")).contentLength(bytes.length)
                .cacheControl(CacheControl.noStore()).header("X-Artifact-Id",media.artifactId())
                .header("X-Content-Type-Options","nosniff").eTag(media.digest()).body(bytes);
    }
}
