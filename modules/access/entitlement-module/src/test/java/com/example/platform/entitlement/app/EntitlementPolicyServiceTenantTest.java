package com.example.platform.entitlement.app;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EntitlementPolicyServiceTenantTest {

    private EntitlementPolicyService service;

    @BeforeEach
    void setUp() {
        service = new EntitlementPolicyService(java.util.Optional.empty());
    }

    @Test
    void getTierReturnsFreeForUnknownTenant() {
        String tier = service.getTier("unknown-tenant-xyz");
        assertEquals("FREE", tier, "Unknown tenant should default to FREE tier");
    }

    @Test
    void getTierDoesNotContainTenant1Seed() {
        // After removing hardcoded seed data, "tenant-1" should NOT be pre-seeded in userTiers.
        // getTier returns FREE via getOrDefault, not because "tenant-1" was explicitly put.
        String tier = service.getTier("tenant-1");
        assertEquals("FREE", tier, "tenant-1 should get FREE via default, not via seed data");
        assertNull(service.getDecisionSource("tenant-1"),
                "Absent metadata has no source");
    }

    @Test
    void unknownTenantMetadataDoesNotCreateAuthorityEvidence() {
        assertEquals("FREE", service.getTier("brand-new-tenant"));
        assertNull(service.getDecisionSource("brand-new-tenant"));
    }

    @Test
    void setTierAndGetRoundTrip() {
        service.setTier("my-real-tenant", "PRO");
        assertEquals("PRO", service.getTier("my-real-tenant"));
    }

    @Test
    void multipleTenantsDoNotPolluteEachOther() {
        service.setTier("tenant-alpha", "PRO");
        service.setTier("tenant-beta", "TEAM");
        service.setTier("tenant-gamma", "FREE");

        assertEquals("PRO", service.getTier("tenant-alpha"));
        assertEquals("TEAM", service.getTier("tenant-beta"));
        assertEquals("FREE", service.getTier("tenant-gamma"));
    }

    @Test
    void unknownTenantsDoNotCreateSideEffects() {
        for (int i = 0; i < 100; i++) {
            service.getTier("unknown-" + i);
        }
        for (int i = 0; i < 100; i++) {
            assertNull(service.getDecisionSource("unknown-" + i),
                    "Unknown tenant should not have a decision source from getTier");
        }
    }

}
