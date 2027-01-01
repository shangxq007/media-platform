package com.example.platform.entitlement.app;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.entitlement.domain.*;
import static com.example.platform.entitlement.app.AccessDecisionServiceTest.grant;
import com.example.platform.policy.featureflag.domain.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

class AccessDecisionServiceFeatureFlagTest {

    private AccessDecisionService accessDecisionService;
    private EntitlementDecisionService entitlementDecisionService;
    private AccessDecisionFeatureFlagService featureFlagService;

    @BeforeEach
    void setUp() {
        EntitlementPolicyService policyService = new EntitlementPolicyService(java.util.Optional.empty());
        EntitlementService entitlements = mock(EntitlementService.class);
        when(entitlements.listGrants(any())).thenAnswer(call -> List.of(
                grant(call.getArgument(0), "export.preset.default_1080p"), grant(call.getArgument(0), "render.job.create")));
        QuotaPolicyService quotaPolicyService = new QuotaPolicyService();
        QuotaUsageAuthority quotaUsageAuthority = AccessDecisionServiceTest.emptyUsage();
        var quotaDecisionService = new QuotaDecisionService(quotaPolicyService, quotaUsageAuthority);
        entitlementDecisionService = new EntitlementDecisionService(policyService, entitlements,
                java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(),
                java.util.Optional.of(quotaPolicyService), java.util.Optional.of(quotaUsageAuthority));
        featureFlagService = mock(AccessDecisionFeatureFlagService.class);
        accessDecisionService = new AccessDecisionService(
                entitlementDecisionService, quotaDecisionService, featureFlagService);
    }

    @Test
    void checkIncludesFeatureFlagDataInAllowDecision() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-enterprise", null, "user-1",
                "TENANT", "tenant-enterprise",
                "export", "export", null,
                "export.preset.default_1080p", "default_1080p", null,
                "api", null, Map.of());

        FeatureFlagDecision ffDecision = new FeatureFlagDecision(
                "export.gpu.v2.enabled", true, "enabled",
                "EVALUATED", FeatureFlagProviderType.LOCAL, null,
                "tenant-enterprise", null, "user-1", Instant.now(), Map.of());
        AccessDecisionFeatureFlagService.FeatureFlagAccessResult ffResult =
                new AccessDecisionFeatureFlagService.FeatureFlagAccessResult(
                        List.of(ffDecision), false, List.of());
        when(featureFlagService.evaluateForAccessDecision(request)).thenReturn(ffResult);

        AccessDecision decision = accessDecisionService.check(request);

        assertNotNull(decision);
        assertTrue(decision.allowed());
        assertNotNull(decision.matchedFeatureFlags());
        assertEquals(1, decision.matchedFeatureFlags().size());
        assertFalse(decision.disabledByFeatureFlag());
        assertTrue(decision.featureFlagReasons().isEmpty());
    }

    @Test
    void checkIncludesFeatureFlagDataInDenyDecision() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-1",
                "TENANT", "tenant-1",
                "export", "export", null,
                "export.preset.gpu_h264", "gpu_h264", null,
                "api", null, Map.of());

        FeatureFlagDecision ffDecision = new FeatureFlagDecision(
                "export.gpu.v2.enabled", false, "disabled",
                "FLAG_DISABLED", FeatureFlagProviderType.LOCAL, null,
                "tenant-1", null, "user-1", Instant.now(), Map.of());
        AccessDecisionFeatureFlagService.FeatureFlagAccessResult ffResult =
                new AccessDecisionFeatureFlagService.FeatureFlagAccessResult(
                        List.of(ffDecision), true,
                        List.of("Feature flag 'export.gpu.v2.enabled' is disabled (FLAG_DISABLED)"));
        when(featureFlagService.evaluateForAccessDecision(request)).thenReturn(ffResult);

        AccessDecision decision = accessDecisionService.check(request);

        assertNotNull(decision);
        assertFalse(decision.allowed());
        assertNotNull(decision.matchedFeatureFlags());
        assertTrue(decision.disabledByFeatureFlag());
        assertFalse(decision.featureFlagReasons().isEmpty());
    }

    @Test
    void checkBackwardCompatibilityWithLegacyConstructor() {
        AccessDecision decision = new AccessDecision(
                true, "ALLOW", "TIER", "Access granted",
                "ENTERPRISE", List.of("tier:ENTERPRISE"),
                null, null, null, null, null,
                List.of(), null, false);

        assertTrue(decision.allowed());
        assertNotNull(decision.matchedFeatureFlags());
        assertTrue(decision.matchedFeatureFlags().isEmpty());
        assertFalse(decision.disabledByFeatureFlag());
        assertTrue(decision.featureFlagReasons().isEmpty());
    }

    @Test
    void checkWithQuotaAndFeatureFlags() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-enterprise", null, "user-1",
                "TENANT", "tenant-enterprise",
                "render", "render", null,
                "render.job.create", null, null,
                "api", BigDecimal.valueOf(100L), Map.of());

        AccessDecisionFeatureFlagService.FeatureFlagAccessResult ffResult =
                new AccessDecisionFeatureFlagService.FeatureFlagAccessResult(
                        List.of(), false, List.of());
        when(featureFlagService.evaluateForAccessDecision(request)).thenReturn(ffResult);

        AccessDecision decision = accessDecisionService.check(request);

        assertNotNull(decision);
        assertTrue(decision.allowed());
        assertNotNull(decision.matchedFeatureFlags());
    }

    @Test
    void directEntitlementQueryDoesNotConsultFeatureFlags() {
        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-1",
                "TENANT", "tenant-1",
                "export", "export", null,
                "export.preset.free_720p_watermarked", "free_720p_watermarked", null,
                "api", null, Map.of());

        EntitlementDecision decision = entitlementDecisionService.evaluate(request);
        assertNotNull(decision);
        assertNotNull(decision.currentTier());
        verifyNoInteractions(featureFlagService);
    }

    @Test
    void unrelatedFlagCannotReplaceGrantOrBecomeAnAuthorizationDecision() {
        var request = new AccessCheckRequest("tenant-1", null, "user-1", "TENANT", "tenant-1",
                "render", "render", null, "render.job.create", null, null, "api", null, Map.of());
        var flag = new FeatureFlagDecision("export.gpu.v2.enabled", false, "disabled", "FLAG_DISABLED",
                FeatureFlagProviderType.LOCAL, null, "tenant-1", null, "user-1", Instant.now(), Map.of());
        when(featureFlagService.evaluateForAccessDecision(request)).thenReturn(
                new AccessDecisionFeatureFlagService.FeatureFlagAccessResult(List.of(flag), true, List.of("disabled")));
        var decision = accessDecisionService.check(request);
        assertTrue(decision.allowed());
        assertTrue(decision.disabledByFeatureFlag());
        assertEquals(List.of(flag), decision.matchedFeatureFlags());
        assertEquals("grant-render.job.create", decision.matchedGrantId());
    }
}
