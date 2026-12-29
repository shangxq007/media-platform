package com.example.platform.entitlement.app;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.entitlement.domain.*;
import com.example.platform.entitlement.domain.QuotaUsageQuery;
import com.example.platform.entitlement.api.commercial.CommercialDecisionReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccessDecisionServiceTest {

    private AccessDecisionService accessDecisionService;
    private EntitlementDecisionService entitlementDecisionService;

    @BeforeEach
    void setUp() {
        EntitlementPolicyService policyService = new EntitlementPolicyService(java.util.Optional.empty());
        // Explicitly set tiers for test fixtures (no longer seeded in production code)
        policyService.setTier("tenant-enterprise", "ENTERPRISE");
        policyService.setTier("tenant-1", "FREE");
        policyService.setTier("tenant-pro", "PRO");
        EntitlementService entitlements = mock(EntitlementService.class);
        when(entitlements.listGrants(any())).thenAnswer(call -> List.of(
                grant(call.getArgument(0), "export.preset.default_1080p"),
                grant(call.getArgument(0), "render.job.create"),
                grant(call.getArgument(0), "ai.model.premium")));
        QuotaPolicyService quotaPolicyService = new QuotaPolicyService();
        QuotaUsageAuthority quotaUsageAuthority = AccessDecisionServiceTest.emptyUsage();
        var quotaDecisionService = new QuotaDecisionService(quotaPolicyService, quotaUsageAuthority);
        entitlementDecisionService = new EntitlementDecisionService(policyService, entitlements,
                java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(),
                java.util.Optional.of(quotaPolicyService), java.util.Optional.of(quotaUsageAuthority));
        accessDecisionService = new AccessDecisionService(entitlementDecisionService, quotaDecisionService);
    }

    @Test
    void explicitGrantAllowsAndPreservesDisplayTier() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-enterprise", null, "user-1",
                "TENANT", "tenant-enterprise",
                "export", "export", null,
                "export.preset.default_1080p", "default_1080p", null,
                "api", null, Map.of());

        AccessDecision decision = accessDecisionService.check(request);
        assertNotNull(decision);
        assertTrue(decision.allowed());
        assertEquals("ENTERPRISE", decision.currentTier());
        assertEquals("grant-export.preset.default_1080p", decision.matchedGrantId());
        assertNull(decision.quotaRemaining());
    }

    @Test
    void missingGpuGrantDeniesWithUpgradeOptions() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-1",
                "TENANT", "tenant-1",
                "export", "export", null,
                "export.preset.gpu_h264", "gpu_h264", null,
                "api", null, Map.of());

        AccessDecision decision = accessDecisionService.check(request);
        assertNotNull(decision);
        assertFalse(decision.allowed());
        assertNotNull(decision.upgradeOptions());
        assertFalse(decision.upgradeOptions().isEmpty());
    }

    @Test
    void checkWithQuotaRequest() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-enterprise", null, "user-1",
                "TENANT", "tenant-enterprise",
                "render", "render", null,
                "render.job.create", null, null,
                "api", BigDecimal.valueOf(100L), Map.of());

        AccessDecision decision = accessDecisionService.check(request);
        assertNotNull(decision);
        assertTrue(decision.allowed());
        assertEquals(0, BigDecimal.valueOf(10000).compareTo(decision.quotaRemaining()));
    }

    @Test
    void checkDeniesQuotaExceeded() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-enterprise", null, "user-1",
                "TENANT", "tenant-enterprise",
                "render", "render", null,
                "ai.model.premium", null, null,
                "api", BigDecimal.valueOf(999999L), Map.of());

        AccessDecision decision = accessDecisionService.check(request);
        assertNotNull(decision);
        assertFalse(decision.allowed());
        assertEquals("QUOTA_EXCEEDED", decision.decision());
        assertEquals("QUOTA_POLICY", decision.reasonCode());
        assertEquals(0, BigDecimal.valueOf(100).compareTo(decision.quotaRemaining()));
    }

    @Test
    void evaluateEntitlementReturnsDecision() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-1",
                "TENANT", "tenant-1",
                "export", "export", null,
                "export.preset.free_720p_watermarked", "free_720p_watermarked", null,
                "api", null, Map.of());

        EntitlementDecision decision = entitlementDecisionService.evaluate(request);
        assertNotNull(decision);
        assertNotNull(decision.currentTier());
    }

    @Test
    void checkReturnsDenyWithDefaultDeny() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-1",
                "TENANT", "tenant-1",
                "access", "feature", null,
                "export.preset.team_4k", "team_4k", null,
                "api", null, Map.of());

        AccessDecision decision = accessDecisionService.check(request);
        assertNotNull(decision);
        assertFalse(decision.allowed());
        assertEquals("DEFAULT_DENY", decision.reasonCode());
    }

    static QuotaUsageAuthority emptyUsage() {
        QuotaUsageAuthority quotaUsageAuthority = mock(QuotaUsageAuthority.class);
        when(quotaUsageAuthority.decide(any(QuotaUsageQuery.class))).thenAnswer(invocation -> {
            QuotaUsageQuery query = invocation.getArgument(0);
            boolean allowed = query.requestedUnits().compareTo(query.limitUnits()) <= 0;
            return new com.example.platform.entitlement.api.commercial.QuotaDecision(
                    query.principal(), query.quotaKey(), query.requestedUnits(),
                    query.limitUnits(), 0, allowed,
                    allowed ? CommercialDecisionReason.ALLOWED : CommercialDecisionReason.QUOTA_EXCEEDED,
                    java.util.List.of(), "quota-usage-v1", query.traceId(), query.decidedAt());
        });
        return quotaUsageAuthority;
    }

    static EntitlementGrantView grant(com.example.platform.shared.commercial.PrincipalRef principal, String key) {
        return new EntitlementGrantView("grant-" + key, principal, key, null,
                "TEST", "test", "ACTIVE", java.time.Instant.EPOCH, null, 1, false);
    }
}
