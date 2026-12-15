package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.GrantSharedResourceRequest;
import com.example.platform.entitlement.api.sharing.GrantLedger;

import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.app.UserRepository;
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

class SharingAttributionTest {
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final UserRepository users = mock(UserRepository.class);
    private final GrantLedger store = mock(GrantLedger.class);
    private final ProjectReadQuery projects = mock(ProjectReadQuery.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    private SharedResourceService service(Optional<GrantLedger> storage) {
        return new SharedResourceService(storage, actors, users, projects, request -> AuthorizationDecision.deny("DENY", "test"),
                mock(com.example.platform.auditcontract.api.AuditPort.class));
    }

    @BeforeEach
    void member() {
        TenantContext.set("tenant");
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                new CanonicalActor("owner", ActorType.USER, "tenant", Set.of("MEMBER"), "test")));
        when(users.isUsableMembership("recipient", "tenant")).thenReturn(true);
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private GrantSharedResourceRequest read(String tenant, String by) {
        return new GrantSharedResourceRequest(tenant, null, "project-one", null, by, "recipient", null);
    }

    private final ShareTarget projectTarget = new ShareTarget(
            ShareTarget.Kind.PROJECT, "project-one", "project-one", "ws",
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID());

    private void readable() {
        when(store.resolve("tenant", ShareTarget.Kind.PROJECT, "project-one")).thenReturn(projectTarget);
        when(projects.getProject("tenant", "project-one")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "project-one", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws"));
    }

    @Test
    void readAndAdminAloneCannotCreateEvenADefaultGrant() {
        readable();
        var service = service(Optional.of(store));
        for (String role : Set.of("MEMBER", "ADMIN")) {
            when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                    new CanonicalActor("user", ActorType.USER, "tenant", Set.of(role), "test")));
            for (String label : new String[] {null, "READ", "WRITE", "ADMIN"}) {
                var grant = new GrantSharedResourceRequest(null, null, "project-one", null, null, "recipient", label);
                var error = assertThrows(PlatformException.class, () -> service.grantAccess(grant, null));
                assertEquals(com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION, error.getErrorCode());
            }
        }
        verify(store, never()).save(any(), any());
    }

    @Test
    void rechecksEachExactRequestAndDoesNotConvertAuthorityFailuresIntoDenials() {
        readable();
        var authority = mock(AuthorizationDecisionPort.class);
        var service = new SharedResourceService(Optional.of(store), actors, users, projects, authority,
                mock(com.example.platform.auditcontract.api.AuditPort.class));
        var target = projectTarget;
        var actor = actors.resolveCurrentActor().orElseThrow();
        var deny = AuthorizationDecision.deny("DENY", "test");
        when(authority.decide(ShareOperation.CREATE.on(actor, target, "other", null, null))).thenReturn(deny);
        when(authority.decide(ShareOperation.CREATE.on(actor, target, "recipient", null, null)))
                .thenReturn(AuthorizationDecision.allow("test"), deny).thenThrow(new IllegalStateException("authority unavailable"));
        var grant = read(null, null);
        assertEquals("READ", service.grantAccess(grant, null).permission());
        var over = new GrantSharedResourceRequest(null, null, "project-one", null, null, "recipient", "WRITE");
        assertThrows(PlatformException.class, () -> service.grantAccess(over, null));
        when(users.isUsableMembership("other", "tenant")).thenReturn(true);
        var other = new GrantSharedResourceRequest(null, null, "project-one", null, null, "other", "READ");
        assertThrows(PlatformException.class, () -> service.grantAccess(other, null));
        assertThrows(PlatformException.class, () -> service.grantAccess(grant, null));
        assertThrows(IllegalStateException.class, () -> service.grantAccess(grant, null));
        verify(store).save(any(), eq(target));
    }

    @Test
    void omittedAndMatchingAssertionsPreserveAttributionAndDefaults() {
        readable();
        var approval = mock(AuthorizationDecisionPort.class);
        when(approval.decide(ShareOperation.CREATE.on(actors.resolveCurrentActor().orElseThrow(),
                projectTarget, "recipient", null, null))).thenReturn(AuthorizationDecision.allow("test"));
        var controller = new CollaborationController(new SharedResourceService(
                Optional.of(store), actors, users, projects, approval,
                mock(com.example.platform.auditcontract.api.AuditPort.class)));
        assertEquals(200, controller.grantAccess(read(null, null), request).getStatusCode().value());
        request.addHeader("X-User-ID", "owner");
        assertEquals(200, controller.grantAccess(read("tenant", "owner"), request).getStatusCode().value());
        verify(store, times(2)).save(argThat(grant -> "owner".equals(grant.sharedByUserId())
                && "tenant".equals(grant.tenantId()) && "project".equals(grant.resourceType())
                && "READ".equals(grant.permission()) && grant.expiresAt() == null), any());
    }

    @Test
    void declaredIdentityIsAnAssertionOnly() {
        var controller = new CollaborationController(service(Optional.of(store)));
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, "different"), request));
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("different", null), request));
        request.addHeader("X-User-ID", "different");
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, "owner"), request));
        verifyNoInteractions(store);
    }

    @Test
    void requiresLiveIdentitiesAndCurrentTenant() {
        var controller = new CollaborationController(service(Optional.of(store)));
        when(users.isUsableMembership("recipient", "tenant")).thenReturn(false);
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, null), request));
        verify(users).isUsableMembership("recipient", "tenant");
        TenantContext.clear();
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("tenant", null), request));
        TenantContext.set("tenant");
        when(actors.resolveCurrentActor()).thenReturn(Optional.empty());
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("tenant", "owner"), request));
        verifyNoInteractions(store);
    }

    @Test
    void checksExistingObjectAndRecipientWithoutConferringProjectRights() {
        var controller = new CollaborationController(service(Optional.of(store)));
        var parent = new GrantLedger.ExportParent("project-one", "ws",
                ShareTarget.Kind.CLIENT_SESSION, java.util.UUID.randomUUID());
        var export = new GrantSharedResourceRequest(null, "export", "export-one", null, null, "recipient", "READ");
        when(store.exportParents("tenant", "export-one")).thenReturn(java.util.List.of(parent, parent));
        assertThrows(PlatformException.class, () -> controller.grantAccess(export, request));
        when(store.exportParents("tenant", "export-one")).thenReturn(java.util.List.of(parent));
        when(projects.getProject("tenant", "project-one")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "project-one", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws-other"));
        assertThrows(PlatformException.class, () -> controller.grantAccess(export, request));
        var unknown = new GrantSharedResourceRequest(null, "project", "project-one", null, null, "recipient", "unknown");
        assertThrows(PlatformException.class, () -> controller.grantAccess(unknown, request));
        verify(store, never()).save(any(), any());
    }

    @Test
    void aMissingWriterCannotProduceAReceipt() {
        var controller = new CollaborationController(service(Optional.empty()));
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, null), request));
    }
}
