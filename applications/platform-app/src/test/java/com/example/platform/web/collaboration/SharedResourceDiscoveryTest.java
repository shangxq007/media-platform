package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.SharedResourceCollaborationAccessAdapter;
import com.example.platform.identity.app.SharingScenario;

import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.web.TenantContext;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SharedResourceDiscoveryTest {
    @Test
    void expiryIsExclusiveForBothRecipientListAndDelegatedAction() {
        SharingScenario.verifyExpiry();
    }

    @Test
    void absentProviderHasNeitherProjectsNorAccess() {
        var service = new SharedResourceService(Optional.empty(), Optional::empty,
                mock(com.example.platform.identity.app.UserRepository.class),
                mock(com.example.platform.identity.api.project.ProjectReadQuery.class),
                request -> AuthorizationDecision.allow("discovery-test"),
                mock(com.example.platform.auditcontract.api.AuditPort.class));
        assertEquals(0, service.listSharedResources("t", "user").get("totalShared"));
        assertFalse(new SharedResourceCollaborationAccessAdapter(org.mockito.Mockito.mock(com.example.platform.identity.app.WorkspaceService.class), Optional::empty, request -> fail("anonymous"))
                .hasSharedAccess("t", "user", "project", "p", "read"));
    }

    @Test
    void failureOfAnInstalledProviderIsNotAnEmptyShareList() {
        var service = SharingScenario.unavailableProvider();
        TenantContext.set("t");
        try {
            assertThrows(IllegalStateException.class, () -> service.listSharedResources("t", "user"));
        } finally {
            TenantContext.clear();
        }
    }
}
