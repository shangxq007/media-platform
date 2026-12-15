package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.SharingScenario;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.app.UserRepository;
import com.example.platform.security.AdminAuditHelper;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharingScopeTest {
    private final SharingScenario sharing = new SharingScenario();
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final ProjectReadQuery projects = mock(ProjectReadQuery.class);
    private final AuthorizationDecisionPort decisions = mock(AuthorizationDecisionPort.class);
    private final SharedResourceService service =
            sharing.service(actors, mock(UserRepository.class), projects, decisions);
    private final AdminAuditHelper audit = mock(AdminAuditHelper.class);
    private final SharedResourceAdminController admin = new SharedResourceAdminController(service, audit);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    private void role(String role) {
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                new CanonicalActor("member", ActorType.USER, "tenant", Set.of(role), "test")));
    }

    @BeforeEach
    void setup() {
        TenantContext.set("tenant");
        request.addUserRole("ADMIN");
        when(decisions.decide(any())).thenReturn(AuthorizationDecision.allow("test"));
        role("ADMIN");
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void adminListAndRevokeResolveCurrentMembershipSeparately() {
        sharing.emptyCurrent();
        assertTrue(admin.listGrants(null, false, request).isEmpty());
        role("MEMBER");
        assertThrows(PlatformException.class, () -> admin.revokeGrant("record", request));
        sharing.assertOnlyCurrent();
        verify(audit).logDenied(request, "ADMIN_REVOKE_SHARED_GRANT", "shared_resource", "record", "tenant");
    }

    @Test
    void rejectedSelectionIsAttributedOnlyToTheAuthenticatedScope() {
        assertThrows(SecurityException.class, () -> admin.listGrants("different", false, request));
        verify(audit).logDenied(request, "ADMIN_LIST_SHARED_GRANTS", "shared_resource", null, "tenant");
        sharing.assertUnused();
    }

    @Test
    void listNeverReportsSuccessBeforeTheReadCompletes() {
        sharing.unavailableHistory();
        assertThrows(IllegalStateException.class, () -> admin.listGrants("tenant", true, request));
        verify(audit, never()).log(request, "ADMIN_LIST_SHARED_GRANTS", "shared_resource", null, "tenant", "SUCCESS");
    }

    @Test
    void ordinaryAndAdministrativeWithdrawalAreDifferentCommands() {
        when(projects.getProject("tenant", "p")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "p", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws"));
        var target = sharing.withdrawal();
        var ordinary = new CollaborationController(service);
        assertEquals(200, ordinary.revokeMyGrant("mine", null).getStatusCode().value());
        assertEquals(404, ordinary.revokeMyGrant("mine", null).getStatusCode().value());
        sharing.management();
        assertEquals(200, admin.revokeGrant("managed", request).getStatusCode().value());
        assertEquals(404, admin.revokeGrant("managed", request).getStatusCode().value());
        sharing.assertSeparateWithdrawals(target);
    }
}
