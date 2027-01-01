package com.example.platform.web.collaboration;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.GrantSharedResourceRequest;
import com.example.platform.identity.app.SharingScenario;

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
    private final SharingScenario sharing = new SharingScenario();
    private final ProjectReadQuery projects = mock(ProjectReadQuery.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    private SharedResourceService denied() {
        return sharing.service(actors, users, projects, request -> AuthorizationDecision.deny("DENY", "test"));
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
        sharing.readable(projectTarget);
        when(projects.getProject("tenant", "project-one")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "project-one", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws"));
    }

    @Test
    void readAndAdminAloneCannotCreateEvenADefaultGrant() {
        readable();
        var service = denied();
        for (String role : Set.of("MEMBER", "ADMIN")) {
            when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                    new CanonicalActor("user", ActorType.USER, "tenant", Set.of(role), "test")));
            for (String label : new String[] {null, "READ", "WRITE", "ADMIN"}) {
                var grant = new GrantSharedResourceRequest(null, null, "project-one", null, null, "recipient", label);
                var error = assertThrows(PlatformException.class, () -> service.grantAccess(grant, null));
                assertEquals(com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION, error.getErrorCode());
            }
        }
        sharing.assertNoWrites();
    }

    @Test
    void rechecksEachExactRequestAndDoesNotConvertAuthorityFailuresIntoDenials() {
        readable();
        var authority = mock(AuthorizationDecisionPort.class);
        var service = sharing.service(actors, users, projects, authority);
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
        sharing.assertSaved(target);
    }

    @Test
    void omittedAndMatchingAssertionsPreserveAttributionAndDefaults() {
        readable();
        var approval = mock(AuthorizationDecisionPort.class);
        when(approval.decide(ShareOperation.CREATE.on(actors.resolveCurrentActor().orElseThrow(),
                projectTarget, "recipient", null, null))).thenReturn(AuthorizationDecision.allow("test"));
        var controller = new CollaborationController(sharing.service(actors, users, projects, approval));
        assertEquals(200, controller.grantAccess(read(null, null), request).getStatusCode().value());
        request.addHeader("X-User-ID", "owner");
        assertEquals(200, controller.grantAccess(read("tenant", "owner"), request).getStatusCode().value());
        sharing.assertDefaults();
    }

    @Test
    void declaredIdentityIsAnAssertionOnly() {
        var controller = new CollaborationController(denied());
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, "different"), request));
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("different", null), request));
        request.addHeader("X-User-ID", "different");
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, "owner"), request));
        sharing.assertUnused();
    }

    @Test
    void requiresLiveIdentitiesAndCurrentTenant() {
        var controller = new CollaborationController(denied());
        when(users.isUsableMembership("recipient", "tenant")).thenReturn(false);
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, null), request));
        verify(users).isUsableMembership("recipient", "tenant");
        TenantContext.clear();
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("tenant", null), request));
        TenantContext.set("tenant");
        when(actors.resolveCurrentActor()).thenReturn(Optional.empty());
        assertThrows(PlatformException.class, () -> controller.grantAccess(read("tenant", "owner"), request));
        sharing.assertUnused();
    }

    @Test
    void checksExistingObjectAndRecipientWithoutConferringProjectRights() {
        var controller = new CollaborationController(denied());
        var export = new GrantSharedResourceRequest(null, "export", "export-one", null, null, "recipient", "READ");
        sharing.exportParents(true);
        assertThrows(PlatformException.class, () -> controller.grantAccess(export, request));
        sharing.exportParents(false);
        when(projects.getProject("tenant", "project-one")).thenReturn(
                new com.example.platform.identity.api.dto.ProjectResponse(
                        "project-one", "tenant", "name", "", "ACTIVE", java.time.Instant.EPOCH, "ws-other"));
        assertThrows(PlatformException.class, () -> controller.grantAccess(export, request));
        var unknown = new GrantSharedResourceRequest(null, "project", "project-one", null, null, "recipient", "unknown");
        assertThrows(PlatformException.class, () -> controller.grantAccess(unknown, request));
        sharing.assertNoWrites();
    }

    @Test
    void aMissingWriterCannotProduceAReceipt() {
        var controller = new CollaborationController(new SharedResourceService(Optional.empty(), actors, users, projects,
                request -> AuthorizationDecision.deny("DENY", "test"), mock(com.example.platform.auditcontract.api.AuditPort.class)));
        assertThrows(PlatformException.class, () -> controller.grantAccess(read(null, null), request));
    }
}
