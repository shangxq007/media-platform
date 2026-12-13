package com.example.platform.web.collaboration;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/me/shared-resources")
public class CollaborationController {

    private final SharedResourceService sharedResourceService;

    public CollaborationController(SharedResourceService sharedResourceService) {
        this.sharedResourceService = sharedResourceService;
    }

    @PostMapping("/grants")
    public ResponseEntity<Map<String, Object>> grantAccess(
            @RequestBody GrantSharedResourceRequest body,
            HttpServletRequest req) {
        if (body.resourceId() == null || body.resourceId().isBlank()
                || body.sharedWithUserId() == null || body.sharedWithUserId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "resourceId and sharedWithUserId are required"));
        }
        var grant = sharedResourceService.grantAccess(body, req.getHeader("X-User-ID"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("grantId", grant.grantId());
        result.put("tenantId", grant.tenantId());
        result.put("resourceType", grant.resourceType());
        result.put("resourceId", grant.resourceId());
        result.put("sharedWithUserId", grant.sharedWithUserId());
        result.put("permission", grant.permission());
        result.put("status", grant.status());
        return ResponseEntity.ok(result);
    }

    @DeleteMapping("/grants/{grantId}")
    public ResponseEntity<Map<String, Object>> revokeMyGrant(@PathVariable String grantId) {
        boolean revoked = sharedResourceService.revokeOwnGrant(grantId);
        if (!revoked) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("grantId", grantId, "status", "REVOKED"));
    }
}
