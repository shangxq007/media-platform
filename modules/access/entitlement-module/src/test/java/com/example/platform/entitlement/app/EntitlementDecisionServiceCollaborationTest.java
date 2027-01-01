package com.example.platform.entitlement.app;

import com.example.platform.entitlement.domain.AccessCheckRequest;
import com.example.platform.entitlement.domain.EntitlementDecision;
import com.example.platform.entitlement.domain.EntitlementGrantView;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.entitlement.domain.QuotaUsageQuery;
import java.util.List;
import java.util.Map;
import com.example.platform.entitlement.api.collaboration.CollaborationAccessPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EntitlementDecisionServiceCollaborationTest {

    private EntitlementPolicyService policyService;
    private CollaborationAccessPort collaborationAccessPort;
    private EntitlementDecisionService decisionService;
    private EntitlementService entitlementService;
    private QuotaUsageAuthority quotaUsageAuthority;

    @BeforeEach
    void setUp() {
        policyService = new EntitlementPolicyService(java.util.Optional.empty());
        collaborationAccessPort = mock(CollaborationAccessPort.class);
        when(collaborationAccessPort.canPreviewMember("tenant-1", "workspace-1", "user-2")).thenReturn(true);
        when(collaborationAccessPort.canPreviewMember("t", "ws", "u")).thenReturn(true);
        entitlementService = mock(EntitlementService.class);
        quotaUsageAuthority = mock(QuotaUsageAuthority.class);
        when(quotaUsageAuthority.currentUsage(any(QuotaUsageQuery.class))).thenReturn(java.math.BigDecimal.ZERO);
        decisionService = new EntitlementDecisionService(
                policyService, entitlementService, java.util.Optional.empty(),
                java.util.Optional.empty(), java.util.Optional.of(collaborationAccessPort),
                java.util.Optional.of(new QuotaPolicyService()), java.util.Optional.of(quotaUsageAuthority));
    }

    @Test
    void allowsAccessWhenSharedResourceGrantMatches() {
        when(collaborationAccessPort.hasSharedAccess(
                eq("tenant-1"), eq("user-2"), eq("project"), eq("proj-1"), eq("read")))
                .thenReturn(true);

        AccessCheckRequest request = new AccessCheckRequest(
                "tenant-1", null, "user-2", "USER", "user-2",
                "read", "project", "proj-1", null, null, null, "api", null, null);

        EntitlementDecision decision = decisionService.evaluate(request);

        assertTrue(decision.allowed());
        assertEquals("SHARED_RESOURCE_GRANT", decision.reasonCode());
    }
    private static AccessCheckRequest composition(String requiredVersion) {
        return new AccessCheckRequest("t", "ws", "u", "USER", "u",
                "composition.admit", "COMPOSITION", "composition-1", "render.job.create", null, null, "WEB", null, Map.of(),
                new AccessCheckRequest.VersionedRequirement("render.job.create", requiredVersion, "composition",
                        java.time.Instant.parse("2026-09-01T00:00:00Z"), java.time.Instant.parse("2026-10-01T00:00:00Z")));
    }

    @Test
    void directGrantPublishesRemainingQuota() {
        var member = new PrincipalRef("t", PrincipalType.USER, "u", "ws", null);
        when(entitlementService.listGrants(member)).thenReturn(List.of(grant(member, "grant-1", 7)));
        EntitlementDecision decision = decisionService.evaluate(composition("7"));
        assertTrue(decision.allowed());
        assertEquals("grant-1", decision.matchedGrantId());
        assertEquals(7, decision.authoritativeGrant().version());
        assertTrue(decision.quotaRemaining().signum() > 0);
    }

    @Test
    void mismatchedPublishedGrantVersionFailsClosed() {
        var member = new PrincipalRef("t", PrincipalType.USER, "u", "ws", null);
        when(entitlementService.listGrants(member)).thenReturn(List.of(grant(member, "grant-1", 6)));
        assertTrue(decisionService.evaluate(composition("6")).allowed());
        EntitlementDecision decision = decisionService.evaluate(composition("7"));
        assertTrue(!decision.allowed());
        assertEquals("DEFAULT_DENY", decision.reasonCode());
    }

    @Test
    void unversionedPreviewCannotSubstituteGrantZeroForPublishedVersionOne() {
        var member = new PrincipalRef("t", PrincipalType.USER, "u", "ws", null);
        when(entitlementService.listGrants(member)).thenReturn(List.of(grant(member, "new", 0)));
        assertEquals("new", decisionService.evaluate(query(Map.of())).matchedGrantId());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> composition("0"));
        org.junit.jupiter.api.Assertions.assertFalse(decisionService.evaluate(composition("1")).allowed());
    }

    @Test
    void invalidPoolBalancesCannotProduceAvailability() {
        var pool = mock(com.example.platform.entitlement.infrastructure.WorkspaceEntitlementPoolRepository.class);
        var checks = new EntitlementDecisionService(policyService, entitlementService, java.util.Optional.empty(),
                java.util.Optional.of(pool), java.util.Optional.of(collaborationAccessPort),
                java.util.Optional.of(new QuotaPolicyService()), java.util.Optional.of(quotaUsageAuthority));
        for (long used : List.of(Long.MIN_VALUE, -1L, 10L, 11L)) {
            when(pool.findByWorkspaceAndFeature("ws", "render.job.create")).thenReturn(java.util.Optional.of(
                    new com.example.platform.entitlement.domain.WorkspaceEntitlementPool(
                            "p", "ws", "render.job.create", 10, used, "month", null, null)));
            org.junit.jupiter.api.Assertions.assertFalse(checks.evaluate(query(Map.of())).allowed());
        }
    }

    @Test
    void filterBeforeCheckingAmbiguityAndNeverInferPriority() {
        var member = new PrincipalRef("t", PrincipalType.USER, "u", "ws", null);
        var general = PrincipalRef.tenantScoped("t", PrincipalType.USER, "u");
        var scoped = grant(member, "one", 7);
        var other = grant(general, "two", 4);
        for (var rows : List.of(List.of(scoped, other), List.of(other, scoped))) {
            when(entitlementService.listGrants(member)).thenReturn(rows);
            assertEquals("one", decisionService.evaluate(query(Map.of("requiredEntitlementVersion", "7"))).matchedGrantId());
            assertTrue(!decisionService.evaluate(query(Map.of())).allowed());
            assertEquals("one", decisionService.evaluate(query(Map.of("requestedGrantId", "one"))).matchedGrantId());
            assertTrue(!decisionService.evaluate(query(Map.of("requestedGrantId", "unknown"))).allowed());
        }
        when(entitlementService.listGrants(member)).thenReturn(List.of(scoped, grant(member, "three", 7)));
        assertTrue(!decisionService.evaluate(query(Map.of("requiredEntitlementVersion", "7"))).allowed());
    }

    @Test
    void noForeignSubjectCanSupplyTheGrant() {
        for (var foreign : List.of(new PrincipalRef("foreign", PrincipalType.USER, "u", "ws", null),
                new PrincipalRef("t", PrincipalType.USER, "stranger", "ws", null),
                new PrincipalRef("t", PrincipalType.USER, "u", "other", null))) {
            when(entitlementService.listGrants(any())).thenReturn(List.of(grant(foreign, "one", 7)));
            assertTrue(!decisionService.evaluate(query(Map.of())).allowed());
        }
    }

    private static AccessCheckRequest query(Map<String,Object> context) {
        return new AccessCheckRequest("t", "ws", "u", "USER", "u", "read", "workspace", "ws",
                "render.job.create", null, null, "workspace-preview", null, context);
    }

    private static EntitlementGrantView grant(PrincipalRef member, String id, long version) {
        return new EntitlementGrantView(id, member, "render.job.create", null, "TEST", "source",
                "ACTIVE", java.time.Instant.EPOCH, null, version, member.workspaceId() != null);
    }

    @Test
    void failedReadOrMissingMembershipCannotUseAnAvailablePool() {
        var pool = mock(com.example.platform.entitlement.infrastructure.WorkspaceEntitlementPoolRepository.class);
        var checks = new EntitlementDecisionService(policyService, entitlementService, java.util.Optional.empty(),
                java.util.Optional.of(pool), java.util.Optional.of(collaborationAccessPort),
                java.util.Optional.of(new QuotaPolicyService()), java.util.Optional.of(quotaUsageAuthority));
        when(pool.findByWorkspaceAndFeature("ws", "render.job.create")).thenReturn(java.util.Optional.of(
                new com.example.platform.entitlement.domain.WorkspaceEntitlementPool(
                        "p", "ws", "render.job.create", 10, 0, "month", null, null)));
        when(collaborationAccessPort.canPreviewMember("t", "ws", "u")).thenReturn(false, true, true);
        when(entitlementService.listGrants(any())).thenThrow(new IllegalStateException("offline")).thenReturn(List.of());
        assertTrue(!checks.evaluate(query(Map.of())).allowed());
        org.mockito.Mockito.verifyNoInteractions(entitlementService);
        assertTrue(!checks.evaluate(query(Map.of())).allowed());
        org.mockito.Mockito.verifyNoInteractions(pool);
        assertEquals("p", checks.evaluate(query(Map.of())).matchedWorkspacePoolId());
    }

    @Test
    void sharingAProjectDoesNotEnableCommercialFeatures() {
        when(collaborationAccessPort.hasSharedAccess(any(), any(), any(), any(), any())).thenReturn(true);
        var request = new AccessCheckRequest("t", null, "u", "USER", "u", "read", "project", "p",
                "render.job.create", null, null, "api", null, Map.of());
        assertTrue(!decisionService.evaluate(request).allowed());
    }

    @Test
    void onlyOneExactTenantFeatureOverrideMayApply() {
        var overrides = mock(com.example.platform.entitlement.infrastructure.EntitlementOverrideRepository.class);
        var checks = new EntitlementDecisionService(policyService, entitlementService, java.util.Optional.of(overrides),
                java.util.Optional.empty(), java.util.Optional.of(collaborationAccessPort),
                java.util.Optional.of(new QuotaPolicyService()), java.util.Optional.of(quotaUsageAuthority));
        var request = new AccessCheckRequest("t", null, "u", "TENANT", "t", "read", null, null,
                "render.job.create", null, null, "internal", null, Map.of());
        var valid = override("t", "FEATURE_ADD", "render.job.create");
        for (var row : List.of(override("other", "FEATURE_ADD", "render.job.create"),
                override("t", "FEATURE_ADD", "other"), override("t", "LIMIT", "render.job.create"))) {
            when(overrides.findActiveBySubjectId("t")).thenReturn(List.of(row));
            assertTrue(!checks.evaluate(request).allowed());
        }
        when(overrides.findActiveBySubjectId("t")).thenReturn(List.of(valid, valid));
        assertTrue(!checks.evaluate(request).allowed());
        when(overrides.findActiveBySubjectId("t")).thenReturn(List.of(valid));
        assertEquals("override-id", checks.evaluate(request).matchedOverrideId());
    }

    private static com.example.platform.entitlement.domain.EntitlementOverride override(
            String tenant, String kind, String feature) {
        return new com.example.platform.entitlement.domain.EntitlementOverride(
                "override-id", "TENANT", tenant, kind, "{\"features\":[\"" + feature + "\"]}",
                java.time.Instant.EPOCH, null, "ACTIVE", null, null);
    }

    @Test
    void aShareAndIndependentMembershipDoNotProveTheSameScope() {
        when(collaborationAccessPort.hasSharedAccess("t", "u", "project", "p", "read")).thenReturn(true);
        var request = new AccessCheckRequest("t", "ws", "u", "USER", "u", "read", "project", "p",
                null, null, null, "api", null, Map.of());
        assertTrue(!decisionService.evaluate(request).allowed());
    }
}
