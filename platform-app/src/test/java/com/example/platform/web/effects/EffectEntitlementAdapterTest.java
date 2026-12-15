package com.example.platform.web.effects;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EffectEntitlementAdapterTest {
    @Test
    void catalogPresenceNeverGrantsPermission() {
        var access = mock(com.example.platform.entitlement.app.EntitlementService.class);
        var decision = mock(com.example.platform.entitlement.domain.AccessDecision.class);
        var effects = mock(com.example.platform.render.api.port.EffectAvailability.class);
        var adapter = new EffectEntitlementAdapter(access, effects);
        var keys = java.util.List.of("x");
        when(effects.status("x")).thenReturn(com.example.platform.render.api.port.EffectAvailability.Status.UNKNOWN,
                com.example.platform.render.api.port.EffectAvailability.Status.AVAILABLE);
        assertThrows(IllegalArgumentException.class, () -> adapter.validateEffectAccess("t", "", keys, null));
        verifyNoInteractions(access);
        when(access.checkFeature(any(), eq("effect.x"))).thenReturn(decision);
        assertThrows(IllegalArgumentException.class, () -> adapter.validateEffectAccess("t", "", keys, null));
        when(decision.allowed()).thenReturn(true);
        adapter.validateEffectAccess("t", "", keys, null);
    }
}
