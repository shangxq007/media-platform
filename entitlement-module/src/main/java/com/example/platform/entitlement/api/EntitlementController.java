package com.example.platform.entitlement.api;

import com.example.platform.entitlement.app.AccessDecisionService;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.*;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class EntitlementController {
    private final EntitlementService entitlementService;
    private final EntitlementPolicyService entitlementPolicyService;
    private final AccessDecisionService accessDecisionService;

    public EntitlementController(EntitlementService entitlementService,
            EntitlementPolicyService entitlementPolicyService,
            AccessDecisionService accessDecisionService) {
        this.entitlementService = entitlementService;
        this.entitlementPolicyService = entitlementPolicyService;
        this.accessDecisionService = accessDecisionService;
    }

    @GetMapping("/tenants/{tenantId}/entitlements")
    public Map<String, Object> getEntitlements(@PathVariable String tenantId) {
        String contextTenant = com.example.platform.shared.web.TenantContext.get();
        if (contextTenant == null || !contextTenant.equals(tenantId)) {
            throw new IllegalArgumentException("Tenant ID does not match authenticated tenant");
        }
        EntitlementSnapshot snapshot = entitlementService.getSnapshot(
                PrincipalRef.tenantScoped(tenantId, PrincipalType.ORGANIZATION, tenantId));
        return Map.of(
                "tenantId", tenantId,
                "entitlements", snapshot
        );
    }

    @GetMapping("/entitlements/me/capabilities")
    public Map<String, Object> getMyCapabilities(
            @RequestAttribute(name = "jwt.subject", required = false) String userId) {
        String effectiveTenant = com.example.platform.shared.web.TenantContext.get();
        if (effectiveTenant == null || effectiveTenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        if (userId == null || userId.isBlank()) {
            throw new com.example.platform.shared.web.PlatformException(
                    com.example.platform.shared.web.CommonErrorCode.AUTHENTICATION_REQUIRED);
        }
        PrincipalRef principal = PrincipalRef.tenantScoped(
                effectiveTenant, PrincipalType.USER, userId);
        return Map.of(
                "tenantId", effectiveTenant,
                "userId", userId,
                "commercialTierMetadata", entitlementPolicyService.getTier(effectiveTenant),
                "entitlements", entitlementService.getSnapshot(principal)
        );
    }

    @PostMapping("/render/export/validate")
    public Map<String, Object> validateExport(
            @RequestAttribute(name = "jwt.subject", required = false) String userId,
            @RequestBody ExportValidationRequest request) {
        String effectiveTenant = com.example.platform.shared.web.TenantContext.get();
        if (effectiveTenant == null || effectiveTenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        if (userId == null || userId.isBlank())
            throw new com.example.platform.shared.web.PlatformException(
                    com.example.platform.shared.web.CommonErrorCode.AUTHENTICATION_REQUIRED);
        String effectiveUser = userId;
        AccessCheckRequest accessRequest = new AccessCheckRequest(
                effectiveTenant, null, effectiveUser,
                "USER", effectiveUser,
                "export", "export", null,
                "export.preset." + request.preset(), request.preset(), null,
                "api", null, null);

        AccessDecision decision = accessDecisionService.check(accessRequest);

        Map<String, Object> result = new HashMap<>();
        result.put("allowed", decision.allowed());
        result.put("decision", decision.decision());
        result.put("reasonCode", decision.reasonCode());
        result.put("userFriendlyMessage", decision.userFriendlyMessage());
        result.put("currentTier", decision.currentTier());
        result.put("matchedPolicies", decision.matchedPolicies());
        result.put("matchedGrantId", decision.matchedGrantId());
        result.put("matchedOverrideId", decision.matchedOverrideId());
        result.put("matchedWorkspacePoolId", decision.matchedWorkspacePoolId());
        result.put("quotaRemaining", decision.quotaRemaining());
        result.put("recommendedAlternative", decision.recommendedAlternative());
        result.put("upgradeOptions", decision.upgradeOptions());
        result.put("expiresAt", decision.expiresAt());
        result.put("requiresReview", decision.requiresReview());
        result.put("authority", "EntitlementService");
        return result;
    }

    @PostMapping("/entitlements/policies/refresh")
    public Map<String, Object> refreshPolicies() {
        entitlementPolicyService.refreshPolicies();
        return Map.of("status", "refreshed");
    }

    @PutMapping("/tenants/{tenantId}/tier")
    public Map<String, Object> setTenantTier(@PathVariable String tenantId, @RequestBody TierUpdateRequest body) {
        entitlementPolicyService.setTier(tenantId, body.tier());
        return Map.of(
                "tenantId", tenantId,
                "tier", entitlementPolicyService.getTier(tenantId),
                "decisionSource", entitlementPolicyService.getDecisionSource(tenantId));
    }

    @PostMapping("/entitlements/access-check")
    public Map<String, Object> accessCheck(
            @RequestAttribute(name = "jwt.subject", required = false) String userId,
            @RequestBody AccessCheckBody body) {
        String effectiveTenant = com.example.platform.shared.web.TenantContext.get();
        if (effectiveTenant == null || effectiveTenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        if (userId == null || userId.isBlank())
            throw new com.example.platform.shared.web.PlatformException(
                    com.example.platform.shared.web.CommonErrorCode.AUTHENTICATION_REQUIRED);
        if (body.tenantId() != null && !effectiveTenant.equals(body.tenantId())
                || body.userId() != null && !userId.equals(body.userId())
                || body.subjectId() != null && !userId.equals(body.subjectId())
                || body.subjectType() != null && !"USER".equalsIgnoreCase(body.subjectType()))
            throw new com.example.platform.shared.web.PlatformException(
                    com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION);
        String effectiveUser = userId;
        AccessCheckRequest request = new AccessCheckRequest(
                effectiveTenant,
                body.workspaceId(),
                effectiveUser,
                "USER", effectiveUser,
                body.action() != null ? body.action() : "read",
                body.resourceType(),
                body.resourceId(),
                body.featureKey(),
                body.requestedPreset(),
                body.providerKey(),
                "api",
                body.requestedQuota(),
                body.context());
        AccessDecision decision = accessDecisionService.check(request);
        return Map.of(
                "allowed", decision.allowed(),
                "decision", decision.decision(),
                "reasonCode", decision.reasonCode(),
                "message", decision.userFriendlyMessage(),
                "currentTier", decision.currentTier(),
                "matchedPolicies", decision.matchedPolicies());
    }

    @GetMapping("/entitlements/subjects/{subjectId}")
    public EntitlementSnapshot snapshot(@PathVariable String subjectId,
            @RequestAttribute(name = "jwt.subject") String actor) {
        if (!subjectId.equals(actor)) throw new com.example.platform.shared.web.PlatformException(
                com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION);
        String tenantId = com.example.platform.shared.web.TenantContext.get();
        if (tenantId == null || tenantId.isBlank()) throw new IllegalArgumentException("Tenant context is required");
        return entitlementService.getSnapshot(
                PrincipalRef.tenantScoped(tenantId, PrincipalType.USER, subjectId));
    }

    public record ExportValidationRequest(
            String preset,
            String outputFormat,
            Long estimatedDurationSeconds,
            List<String> effectKeys,
            String timelineJson) {}

    public record TierUpdateRequest(String tier) {}

    public record AccessCheckBody(
            String tenantId,
            String userId,
            String workspaceId,
            String subjectType,
            String subjectId,
            String action,
            String resourceType,
            String resourceId,
            String featureKey,
            String requestedPreset,
            String providerKey,
            java.math.BigDecimal requestedQuota,
            java.util.Map<String, Object> context) {}
}
