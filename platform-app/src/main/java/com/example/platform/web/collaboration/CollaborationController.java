package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.GrantSharedResourceRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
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

    @Operation(description = "Legacy returns the grant. With Idempotency-Key returns only the initiating "
            + "member's seven-day receipt. Conflicting or stale intent returns 409.",
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER,
                    description = "Client epoch milliseconds, hyphen, lowercase UUID v4. Reuse only for the same intent."))
    @PostMapping("/grants")
    public ResponseEntity<?> grantAccess(
            @RequestBody GrantSharedResourceRequest body,
            HttpServletRequest req) {
        if (body.resourceId() == null || body.resourceId().isBlank()
                || body.sharedWithUserId() == null || body.sharedWithUserId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "resourceId and sharedWithUserId are required"));
        }
        String key = req.getHeader("Idempotency-Key");
        if (key != null) return receipt(sharedResourceService.createOnce(key, body, req.getHeader("X-User-ID")));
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

    private ResponseEntity<SharedResourceService.Receipt> receipt(SharedResourceService.Receipt value) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(value);
    }

    @Operation(operationId = "getOwnSharingOperation", description = "Original commit only, visible to the same authenticated tenant member for "
            + "168 hours. A missing result (404) does not establish failure or current access.")
    @GetMapping("/operations/{operationId}")
    public ResponseEntity<SharedResourceService.Receipt> outcome(@PathVariable String operationId) {
        return sharedResourceService.outcome(operationId).map(this::receipt).orElseGet(() ->
                ResponseEntity.status(404).cacheControl(org.springframework.http.CacheControl.noStore()).build());
    }

    @Operation(description = "Withdraw own grant. A keyed success returns the original seven-day receipt, "
            + "including on replay. Changed intent returns 409. Without a key returns legacy status.")
    @DeleteMapping("/grants/{grantId}")
    public ResponseEntity<?> revokeMyGrant(@PathVariable String grantId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        if (key != null) return receipt(sharedResourceService.withdrawOnce(key, grantId));
        boolean revoked = sharedResourceService.revokeOwnGrant(grantId);
        if (!revoked) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("grantId", grantId, "status", "REVOKED"));
    }
}
