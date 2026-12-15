package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.entitlement.api.collaboration.SharedResourceGrant;
import com.example.platform.entitlement.api.sharing.GrantLedger;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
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

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharingScopeTest {
    private final GrantLedger store = mock(GrantLedger.class);
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final ProjectReadQuery projects = mock(ProjectReadQuery.class);
    private final AuthorizationDecisionPort decisions = mock(AuthorizationDecisionPort.class);
    private final SharedResourceService service =
            new SharedResourceService(Optional.of(store), actors, mock(UserRepository.class), projects, decisions,
                mock(com.example.platform.auditcontract.api.AuditPort.class));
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
        when(store.findManaged("tenant", "member", true, false)).thenReturn(List.of());
        assertTrue(admin.listGrants(null, false, request).isEmpty());
        role("MEMBER");
        assertThrows(PlatformException.class, () -> admin.revokeGrant("record", request));
        verify(store).findManaged("tenant", "member", true, false);
        verifyNoMoreInteractions(store);
        verify(audit).logDenied(request, "ADMIN_REVOKE_SHARED_GRANT", "shared_resource", "record", "tenant");
    }

    @Test
    void rejectedSelectionIsAttributedOnlyToTheAuthenticatedScope() {
        assertThrows(SecurityException.class, () -> admin.listGrants("different", false, request));
        verify(audit).logDenied(request, "ADMIN_LIST_SHARED_GRANTS", "shared_resource", null, "tenant");
        verifyNoInteractions(store);
    }

    @Test
    void listNeverReportsSuccessBeforeTheReadCompletes() {
        when(store.findManaged("tenant", "member", true, true)).thenThrow(new IllegalStateException("test read"));
        assertThrows(IllegalStateException.class, () -> admin.listGrants("tenant", true, request));
        verify(audit, never()).log(request, "ADMIN_LIST_SHARED_GRANTS", "shared_resource", null, "tenant", "SUCCESS");
    }

    @Test
    void ordinaryAndAdministrativeWithdrawalAreDifferentCommands() {
        when(projects.getProject("tenant", "p")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "p", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws"));
        var target = new ShareTarget(ShareTarget.Kind.PROJECT, "p", "p", "ws",
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
        when(store.resolve("tenant", ShareTarget.Kind.PROJECT, "p")).thenReturn(target);
        var original = mock(SharedResourceGrant.class);
        when(original.sharedWithUserId()).thenReturn("recipient");
        when(original.resourceType()).thenReturn("project");
        when(original.resourceId()).thenReturn("p");
        when(store.lockOwn("tenant", "member", "mine")).thenReturn(List.of(original)).thenReturn(List.of());
        when(store.revokeOwn("tenant", "member", "mine", target)).thenReturn(true);
        var ordinary = new CollaborationController(service);
        assertEquals(200, ordinary.revokeMyGrant("mine", null).getStatusCode().value());
        assertEquals(404, ordinary.revokeMyGrant("mine", null).getStatusCode().value());
        when(store.revokeManaged("tenant", "member", "managed")).thenReturn(
                Optional.of(new com.example.platform.entitlement.api.collaboration.SharingRelationships.ManagedObject(
                        "p", "ws")), Optional.empty());
        assertEquals(200, admin.revokeGrant("managed", request).getStatusCode().value());
        assertEquals(404, admin.revokeGrant("managed", request).getStatusCode().value());
        verify(store, times(2)).lockOwn("tenant", "member", "mine");
        verify(store).resolve("tenant", ShareTarget.Kind.PROJECT, "p");
        verify(store).revokeOwn("tenant", "member", "mine", target);
        verify(store, times(2)).revokeManaged("tenant", "member", "managed");
        verifyNoMoreInteractions(store);
    }
}
