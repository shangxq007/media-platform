package com.example.platform.entitlement.api;

import com.example.platform.entitlement.app.AccessDecisionService;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.EntitlementSnapshot;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MyCapabilitiesTest {
    private final EntitlementService snapshots = mock(EntitlementService.class);
    private final EntitlementPolicyService tiers = mock(EntitlementPolicyService.class);
    private final EntitlementController controller =
            new EntitlementController(snapshots, tiers, mock(AccessDecisionService.class));

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void usesAuthenticatedMembershipWithinCurrentTenant() throws Exception {
        TenantContext.set("t");
        var ref = PrincipalRef.tenantScoped("t", PrincipalType.USER, "member");
        when(tiers.getTier("t")).thenReturn("FREE");
        when(snapshots.getSnapshot(ref)).thenReturn(
                new EntitlementSnapshot("t:member", List.of(), null, null));
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(get("/api/entitlements/me/capabilities")
                        .requestAttr("jwt.subject", "member").header("X-User-ID", "ignored"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("member"))
                .andExpect(jsonPath("$.entitlements.subjectId").value("t:member"));
        verify(snapshots).getSnapshot(ref);
    }

    @Test
    void noFallbackPrincipal() {
        TenantContext.set("t");
        assertThrows(PlatformException.class, () -> controller.getMyCapabilities(null));
        assertThrows(PlatformException.class, () -> controller.getMyCapabilities(" "));
        verifyNoInteractions(snapshots, tiers);
    }

    @Test
    void userHeadersAndBodyCannotSelectAnotherMembership() {
        TenantContext.set("t");
        var other = new EntitlementController.AccessCheckBody("t", "other", "ws", "USER", "other",
                "read", null, null, "render.job.create", null, null, null, java.util.Map.of());
        assertThrows(PlatformException.class, () -> controller.accessCheck(null, other));
        assertThrows(PlatformException.class, () -> controller.accessCheck("member", other));
        assertThrows(PlatformException.class, () -> controller.snapshot("other", "member"));
        assertThrows(PlatformException.class, () -> controller.validateExport(null, null));
        verifyNoInteractions(snapshots, tiers);
    }
}
