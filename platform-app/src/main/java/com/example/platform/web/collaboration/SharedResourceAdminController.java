package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;

import com.example.platform.security.AdminAuditHelper;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/shared-resources")
public class SharedResourceAdminController {

    private final SharedResourceService sharedResourceService;
    private final AdminAuditHelper auditHelper;

    public SharedResourceAdminController(SharedResourceService sharedResourceService,
                                          AdminAuditHelper auditHelper) {
        this.sharedResourceService = sharedResourceService;
        this.auditHelper = auditHelper;
    }

    @io.swagger.v3.oas.annotations.Operation(description = "Default requires CURRENT. includeRevoked requires "
            + "HISTORY and combines only independently authorized rows for each status.")
    @GetMapping("/grants")
    public List<Map<String, Object>> listGrants(
            @RequestParam(required = false) String tenantId,
            @RequestParam(defaultValue = "false") boolean includeRevoked,
            HttpServletRequest request) {
        String effectiveTenant = managedTenant(request, "ADMIN_LIST_SHARED_GRANTS", null, tenantId);
        List<Map<String, Object>> result;
        try {
            result = sharedResourceService.listGrantsForTenant(effectiveTenant, includeRevoked);
        } catch (RuntimeException failure) {
            failed(request, "ADMIN_LIST_SHARED_GRANTS", null, effectiveTenant, failure);
            throw failure;
        }
        auditHelper.log(request, "ADMIN_LIST_SHARED_GRANTS", "shared_resource", null, effectiveTenant, "SUCCESS");
        return result;
    }

    @io.swagger.v3.oas.annotations.Operation(description = "Require REVOKE for this relation. "
            + "503 SHARE_AUDIT_UNAVAILABLE means rolled back and retryable, the share may remain active.")
    @DeleteMapping("/grants/{grantId}")
    public ResponseEntity<Map<String, Object>> revokeGrant(@PathVariable String grantId,
            HttpServletRequest request) {
        String tenant = managedTenant(request, "ADMIN_REVOKE_SHARED_GRANT", grantId, null);
        boolean revoked;
        try {
            revoked = sharedResourceService.revokeManagedGrant(tenant, grantId);
        } catch (SharedResourceService.AuditUnavailable unavailable) {
            return ResponseEntity.status(503).body(Map.of(
                    "code", "SHARE_AUDIT_UNAVAILABLE", "revoked", false, "retryable", true,
                    "message", "Withdrawal rolled back. The share may still be active."));
        } catch (RuntimeException failure) {
            failed(request, "ADMIN_REVOKE_SHARED_GRANT", grantId, tenant, failure);
            throw failure;
        }
        if (!revoked) {
            auditHelper.log(request, "ADMIN_REVOKE_SHARED_GRANT", "shared_resource", grantId, tenant, "NOT_FOUND");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("grantId", grantId);
        body.put("revoked", revoked);
        body.put("status", revoked ? "REVOKED" : "NOT_FOUND_OR_ALREADY_REVOKED");
        return revoked ? ResponseEntity.ok(body) : ResponseEntity.notFound().build();
    }

    private String managedTenant(HttpServletRequest request, String action, String grantId, String requested) {
        String tenant = TenantContext.get();
        requireAdminRole(request, action, "shared_resource", grantId, tenant);
        try {
            return resolveTenantId(requested);
        } catch (IllegalArgumentException | SecurityException invalidScope) {
            auditHelper.logDenied(request, action, "shared_resource", grantId, tenant);
            throw invalidScope;
        }
    }

    private String resolveTenantId(String requestedTenantId) {
        String contextTenant = TenantContext.get();
        if (contextTenant == null || contextTenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        if (requestedTenantId != null && !requestedTenantId.isBlank()
                && !requestedTenantId.equals(contextTenant)) {
            throw new SecurityException("Tenant ID does not match authenticated tenant");
        }
        return contextTenant;
    }

    private void failed(HttpServletRequest request, String action, String grantId,
                        String tenant, RuntimeException failure) {
        if (failure instanceof PlatformException denied
                && (denied.getErrorCode() == CommonErrorCode.INSUFFICIENT_PERMISSION
                    || denied.getErrorCode() == CommonErrorCode.AUTHENTICATION_REQUIRED)) {
            auditHelper.logDenied(request, action, "shared_resource", grantId, tenant);
        } else {
            auditHelper.log(request, action, "shared_resource", grantId, tenant, "ERROR");
        }
    }

    private void requireAdminRole(HttpServletRequest request, String action,
            String resourceType, String resourceId, String tenantId) {
        // 1. Check Spring Security context (OAuth2 Resource Server path)
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getAuthorities() != null) {
            for (var authority : auth.getAuthorities()) {
                String a = authority.getAuthority();
                if ("ROLE_ADMIN".equals(a) || "ADMIN".equals(a)) {
                    return;
                }
            }
        }
        // 2. Check request.isUserInRole
        if (request.isUserInRole("ADMIN")) {
            return;
        }
        // 3. Check jwt.roles request attribute (Legacy HMAC JWT path)
        if (hasRoleFromRequestAttribute(request, "ADMIN")) {
            return;
        }
        auditHelper.logDenied(request, action, resourceType, resourceId, tenantId);
        throw new SecurityException("Admin role required for this operation");
    }

    private static boolean hasRoleFromRequestAttribute(HttpServletRequest request, String role) {
        Object rolesAttr = request.getAttribute("jwt.roles");
        if (rolesAttr instanceof java.util.List<?> roles) {
            return roles.stream().anyMatch(r -> r != null && role.equalsIgnoreCase(r.toString().trim()));
        } else if (rolesAttr instanceof String rolesStr) {
            for (String r : rolesStr.split(",")) {
                if (role.equalsIgnoreCase(r.trim())) return true;
            }
        }
        return false;
    }
}
