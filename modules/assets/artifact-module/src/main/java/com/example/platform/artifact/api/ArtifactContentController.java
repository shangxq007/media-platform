package com.example.platform.artifact.api;

import com.example.platform.artifact.app.*;
import com.example.platform.shared.identity.ArtifactId;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** Authentication and project authorization precede logical lookup, storage access and response headers. */
@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{renderJobId}/artifacts")
public class ArtifactContentController {
    private final ArtifactContentRead contents;
    private final ArtifactProjectAuthorizationPort projectAuthorization;
    public ArtifactContentController(ArtifactContentRead contents,ArtifactProjectAuthorizationPort projectAuthorization){this.contents=contents;this.projectAuthorization=projectAuthorization;}
    @GetMapping("/{artifactId}/content")
    public ResponseEntity<?> content(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String renderJobId,@PathVariable String artifactId) {
        projectAuthorization.requireRead(tenantId,projectId);
        try {
            var content=contents.read(new ArtifactScope(tenantId,projectId,renderJobId),new ArtifactId(artifactId));
            projectAuthorization.requireRead(tenantId, projectId);
            return ArtifactContentResponse.attachment(content, true);
        } catch (ArtifactApplicationService.ArtifactAccessException failure) {
            return ArtifactContentResponse.unavailable(failure);
        }
    }
}
