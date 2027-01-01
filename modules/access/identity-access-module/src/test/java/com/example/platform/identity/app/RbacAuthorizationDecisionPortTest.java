package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.SharingRelationships;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.AuthorizationContext;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.AuthorizableResourceRef;
import com.example.platform.shared.authorization.AuthorizationResourceType;
import com.example.platform.shared.authorization.CanonicalActor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import com.example.platform.identity.domain.Project;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.Set;

/**
 * Unit tests for {@link RbacAuthorizationDecisionPort} — tenant default-deny
 * (Layer 0) and RBAC (Layer 1) WITHOUT a DB (PermissionService is mocked).
 * AUTH-RED-001/002/003/004/005/006 evidence.
 */
class RbacAuthorizationDecisionPortTest {

    private final PermissionService permissionService = mock(PermissionService.class);
    private final UserRepository users=mock(UserRepository.class);
    private final com.example.platform.identity.infrastructure.WorkspaceRepository workspaces=mock(com.example.platform.identity.infrastructure.WorkspaceRepository.class);
    private final com.example.platform.identity.infrastructure.WorkspaceMemberRepository members=mock(com.example.platform.identity.infrastructure.WorkspaceMemberRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final SharingRelationships relations = mock(SharingRelationships.class);
    private final RbacAuthorizationDecisionPort port=new RbacAuthorizationDecisionPort(
            permissionService, projects, workspaces, members, users,
            new SharingAuthorization(permissionService, projects, members, users, relations));
    @org.junit.jupiter.api.BeforeEach void validOwnerState() {
        when(users.isUsableMembership(anyString(),eq("tenant-a"))).thenReturn(true);
        when(workspaces.findById("ws-1")).thenReturn(java.util.Optional.of(new com.example.platform.identity.domain.Workspace("ws-1","tenant-a","Workspace",null,"FREE",com.example.platform.identity.domain.Workspace.WorkspaceStatus.ACTIVE,java.time.Instant.now(),java.time.Instant.now())));
        when(members.findByWorkspaceIdAndUserId(eq("ws-1"),anyString())).thenAnswer(i->java.util.Optional.of(new com.example.platform.identity.domain.WorkspaceMember("m","ws-1",i.getArgument(1),"VIEWER",com.example.platform.identity.domain.WorkspaceMember.MemberStatus.ACTIVE,java.time.Instant.now(),java.time.Instant.now())));
    }

    @Test
    void crossTenantDeniedEvenWithPermission_AUTHORIZATION_RED_001() {
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of("ADMIN"), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-b");
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.read", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "read"), resource, new AuthorizationContext("web"));

        // Even though RBAC would grant it, cross-tenant must be DENY.
        when(permissionService.hasPermission("u-1", "tenant-a", "tenant-b", "workflow-definition.read")).thenReturn(true);

        AuthorizationDecision decision = port.decide(request);

        assertFalse(decision.allowed());
        assertEquals("TENANT_BOUNDARY", decision.reasonCode());
        verifyNoInteractions(permissionService);
    }

    @Test
    void roleWithoutPermissionDenied_AUTHORIZATION_RED_002() {
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of("VIEWER"), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.publish", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "publish"), resource, new AuthorizationContext("web"));

        when(permissionService.hasTenantPermission("u-1", "tenant-a", "workflow-definition.publish")).thenReturn(false);

        AuthorizationDecision decision = port.decide(request);

        assertFalse(decision.allowed());
        assertEquals("RBAC_DENY", decision.reasonCode());
    }

    @Test
    void sameTenantWithPermissionAllowed() {
        CanonicalActor actor = CanonicalActor.user("admin-1", "tenant-a", Set.of("ADMIN"), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.edit", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "edit"), resource, new AuthorizationContext("web"));

        when(permissionService.hasTenantPermission("admin-1", "tenant-a", "workflow-definition.edit")).thenReturn(true);

        AuthorizationDecision decision = port.decide(request);

        assertTrue(decision.allowed());
        assertEquals("RBAC", decision.ruleRef());
    }

    @Test
    void entitlementSnapshotInContextDoesNotGrantAuthorization_AUTHORIZATION_RED_003() {
        // Context carries an "entitlement" signal, but authorization is decided ONLY by
        // RBAC. An actor without the permission is denied regardless of the signal.
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of(), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationContext ctx = new AuthorizationContext("web", "ws-1",
                Map.of("entitlement.granted", "true", "feature.enabled", "true"));
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.publish", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "publish"), resource, ctx);

        when(permissionService.hasTenantPermission("u-1", "tenant-a", "workflow-definition.publish")).thenReturn(false);

        AuthorizationDecision decision = port.decide(request);
        assertFalse(decision.allowed());
        assertEquals("RBAC_DENY", decision.reasonCode());
    }

    @Test
    void featureFlagInContextDoesNotGrantAuthorization_AUTHORIZATION_RED_004() {
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of(), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationContext ctx = new AuthorizationContext("web", null,
                Map.of("feature-flag:workflow.publish", "true"));
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.publish", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "publish"), resource, ctx);

        when(permissionService.hasTenantPermission("u-1", "tenant-a", "workflow-definition.publish")).thenReturn(false);

        assertFalse(port.decide(request).allowed());
    }

    @Test
    void capabilityInContextDoesNotGrantAuthorization_AUTHORIZATION_RED_005() {
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of(), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationContext ctx = new AuthorizationContext("web", null,
                Map.of("capability", "workflow.publish"));
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.publish", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "publish"), resource, ctx);

        when(permissionService.hasTenantPermission("u-1", "tenant-a", "workflow-definition.publish")).thenReturn(false);

        assertFalse(port.decide(request).allowed());
    }

    @Test
    void systemActorDeniedWithoutExplicitPolicy_AUTHORIZATION_RED_006() {
        // SYSTEM is not a universal implicit allow. A non-system. permission key is denied.
        CanonicalActor system = CanonicalActor.system("system:gc", "tenant-a");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(system,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.archive", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "archive"), resource, new AuthorizationContext("system"));

        AuthorizationDecision decision = port.decide(request);
        assertFalse(decision.allowed());
        assertEquals("SYSTEM_NOT_AUTHORIZED", decision.reasonCode());
    }

    @Test
    void systemActorAllowedOnlyForExplicitSystemPermission() {
        CanonicalActor system = CanonicalActor.system("system:admin", "tenant-a");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(system,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.read", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "read"),
                resource, new AuthorizationContext("system"));
        // Use a system. key to exercise the explicit system policy path.
        var systemAction = new com.example.platform.shared.authorization.AuthorizationAction(
                "system.workflow-definition.read", AuthorizationResourceType.WORKFLOW_DEFINITION, "System read");
        AuthorizationRequest systemKeyRequest = new AuthorizationRequest(system, systemAction, resource, new AuthorizationContext("system"));
        when(permissionService.hasPermission("system:admin", "tenant-a", "tenant-a", "system.workflow-definition.read")).thenReturn(true);

        AuthorizationDecision systemDecision = port.decide(systemKeyRequest);
        assertTrue(systemDecision.allowed());
        assertEquals("SYSTEM_POLICY", systemDecision.ruleRef());
    }

    @Test
    void nullActorTenantDenied() {
        CanonicalActor actor = CanonicalActor.user("u-1", null, Set.of("ADMIN"), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.read", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "read"), resource, new AuthorizationContext("web"));

        assertFalse(port.decide(request).allowed());
        assertEquals("TENANT_BOUNDARY", decisionReason(port, request));
    }

    @Test
    void rbacEvaluationErrorFailsClosed() {
        CanonicalActor actor = CanonicalActor.user("u-1", "tenant-a", Set.of("ADMIN"), "jwt");
        AuthorizableResourceRef resource = new AuthorizableResourceRef(
                AuthorizationResourceType.WORKFLOW_DEFINITION, "def-1", "tenant-a");
        AuthorizationRequest request = new AuthorizationRequest(actor,
                new com.example.platform.shared.authorization.AuthorizationAction("workflow-definition.read", com.example.platform.shared.authorization.AuthorizationResourceType.WORKFLOW_DEFINITION, "read"), resource, new AuthorizationContext("web"));
        when(permissionService.hasTenantPermission(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("DB down"));

        AuthorizationDecision decision = port.decide(request);
        assertFalse(decision.allowed());
        assertEquals("RBAC_ERROR", decision.reasonCode());
    }

    private String decisionReason(RbacAuthorizationDecisionPort port, AuthorizationRequest request) {
        return port.decide(request).reasonCode();
    }

    @Test
    void discoveryDistinguishesMissingFromFailedSecondAssociation() {
        var first = new Project("p1", "tenant-a", "first", "", Project.ProjectStatus.ACTIVE, null, "ws-1");
        var second = new Project("p2", "tenant-a", "second", "", Project.ProjectStatus.ACTIVE, null, "ws-2");
        var actor = CanonicalActor.user("alice", "tenant-a", Set.of(), "jwt");
        var service = new TenantProjectService(null, projects, users, null, () -> Optional.of(actor), port, null);
        when(projects.findByTenantId("tenant-a")).thenReturn(List.of(first, second));
        when(projects.findByIdAndTenant("p1","tenant-a")).thenReturn(Optional.of(first));
        when(projects.findByIdAndTenant("p2","tenant-a")).thenReturn(Optional.of(second));
        when(permissionService.hasPermission("alice","tenant-a","ws-1","READ")).thenReturn(true);
        TenantContext.set("tenant-a");
        try {
            assertEquals(List.of("p1"), service.listProjects("tenant-a").stream().map(p -> p.id()).toList());
            when(workspaces.findById("ws-2")).thenThrow(new IllegalArgumentException("unreadable association"));
            clearInvocations(permissionService, workspaces);
            var error = assertThrows(PlatformException.class, () -> service.listProjects("tenant-a"));
            assertFalse(error.getMessage().contains("unreadable association"));
            var order = inOrder(permissionService, workspaces);
            order.verify(permissionService).hasPermission("alice","tenant-a","ws-1","READ");
            order.verify(workspaces).findById("ws-2");
            when(members.findByWorkspaceIdAndUserId("ws-1","alice")).thenThrow(new java.util.NoSuchElementException());
            assertThrows(PlatformException.class, () -> service.listProjects("tenant-a"));
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void roleNamesAndAdvisorySignalsCannotSupplyTheSharingBasis() {
        var actor = CanonicalActor.user("alice", "tenant-a", Set.of("OWNER", "ADMIN"), "jwt");
        var p = new Project("p1", "tenant-a", "first", "", Project.ProjectStatus.ACTIVE, null, "ws-1");
        var target = new ShareTarget(ShareTarget.Kind.PROJECT, "p1", "p1", "ws-1",
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
        when(projects.findByIdAndTenant("p1", "tenant-a")).thenReturn(Optional.of(p));
        when(permissionService.hasPermission("alice", "tenant-a", "ws-1", "READ")).thenReturn(true);
        when(relations.target("tenant-a", target.kind(), "p1")).thenReturn(Optional.of(target));
        var plain = ShareOperation.CREATE.on(actor, target, "bob", null, null);
        var hints = new java.util.HashMap<>(plain.context().additionalReadOnlySignals());
        hints.put("owner", "alice");
        hints.put("delegate", "alice");
        hints.put("option", "live");
        var request = new AuthorizationRequest(actor, plain.action(), plain.resource(),
                new AuthorizationContext("approval", "ws-1", hints));
        when(relations.basis("tenant-a", target, "alice", "bob"))
                .thenReturn(Optional.of(new SharingRelationships.Basis("other", null)))
                .thenThrow(new IllegalStateException("failed read"));
        assertEquals("SHARING_DENY", port.decide(request).reasonCode());
        assertEquals("RBAC_ERROR", port.decide(request).reasonCode());
        when(users.isUsableMembership("bob", "tenant-a")).thenReturn(false);
        assertEquals("SHARING_DENY", port.decide(request).reasonCode());
        verify(relations, times(2)).basis("tenant-a", target, "alice", "bob");
    }

    @Test
    void untypedKeysAndSystemActorsCannotFallBackToGeneralRbac() {
        var actor = CanonicalActor.user("alice", "tenant-a", Set.of("ADMIN"), "jwt");
        for (String key : List.of("SHARE_CURRENT", "SHARE_ISSUE", "sharing.other", "sharing.CREATE")) {
            var request = new AuthorizationRequest(actor,
                    new com.example.platform.shared.authorization.AuthorizationAction(key, AuthorizationResourceType.GENERIC, "raw"),
                    new AuthorizableResourceRef(AuthorizationResourceType.GENERIC, "item", "tenant-a"),
                    new AuthorizationContext("web"));
            assertFalse(port.decide(request).allowed());
        }
        assertFalse(port.decide(ShareOperation.CURRENT.scoped(
                CanonicalActor.system("system:admin", "tenant-a"), "tenant-a", null)).allowed());
        verifyNoInteractions(permissionService, relations);
    }

    @Test
    void matchingRequiresTheCurrentRecipientAndReadOnly() {
        var actor = CanonicalActor.user("alice", "tenant-a", Set.of("ADMIN"), "jwt");
        for (String action : List.of("write", "edit", "admin", "download", "")) {
            assertFalse(port.decide(ShareOperation.match(actor, "tenant-a", "alice", "project", "p", action)).allowed());
        }
        assertFalse(port.decide(ShareOperation.match(actor, "tenant-a", "bob", "project", "p", "read")).allowed());
        verifyNoInteractions(relations);
        var request = ShareOperation.match(actor, "tenant-a", "alice", "project", "p", "read");
        when(relations.activePermissions("tenant-a", "alice", "project", "p"))
                .thenReturn(List.of("WRITE")).thenReturn(List.of()).thenThrow(new IllegalStateException());
        assertFalse(port.decide(request).allowed());
        assertFalse(port.decide(request).allowed());
        assertEquals("RBAC_ERROR", port.decide(request).reasonCode());
    }
}
