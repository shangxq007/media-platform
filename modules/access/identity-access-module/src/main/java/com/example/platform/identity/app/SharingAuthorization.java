package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.entitlement.api.collaboration.SharingRelationships;
import com.example.platform.identity.domain.User;
import com.example.platform.identity.domain.WorkspaceMember;
import com.example.platform.identity.infrastructure.WorkspaceMemberRepository;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.AuthorizationResourceType;
import org.springframework.stereotype.Component;

/**
 * Sharing rules of the Identity authorization port, after its tenant, project and
 * membership checks. Relationships supply read-only evidence for a specific operation.
 */
@Component
final class SharingAuthorization {
    private final PermissionService permissionService;
    private final ProjectRepository projects;
    private final WorkspaceMemberRepository members;
    private final UserRepository users;
    private final SharingRelationships relationships;

    SharingAuthorization(PermissionService permissionService, ProjectRepository projects,
            WorkspaceMemberRepository members, UserRepository users, SharingRelationships relationships) {
        this.permissionService = permissionService;
        this.projects = projects;
        this.members = members;
        this.users = users;
        this.relationships = java.util.Objects.requireNonNull(relationships);
    }

    AuthorizationDecision decide(AuthorizationRequest request, String workspace) {
        var actor = request.actor();
        var operation = ShareOperation.from(request.action()).orElse(null);
        var resource = request.resource();
        if (operation == null || actor.actorType() != ActorType.USER
                || resource.resourceType() != AuthorizationResourceType.GENERIC) return refused();
        var tenant = resource.tenantId();
        var user = actor.actorId();
        var id = resource.resourceId();
        var project = resource.projectId();
        var selectors = request.context().additionalReadOnlySignals();

        if (operation == ShareOperation.MATCH) {
            String type = selectors.get("type");
            if (!user.equals(selectors.get("recipient")) || id == null || id.isBlank()
                    || !("project".equals(type) || "export".equals(type))
                    || !"READ".equalsIgnoreCase(selectors.get("action"))) return refused();
            return relationships.activePermissions(tenant, user, type, id).stream().anyMatch("READ"::equalsIgnoreCase)
                    ? AuthorizationDecision.allow("SHARING_BOUND_READ") : refused();
        }
        if (operation == ShareOperation.OUTCOME) {
            return user.equals(id) ? AuthorizationDecision.allow("SHARING_INITIATOR") : refused();
        }
        if (operation == ShareOperation.DISCOVER) {
            return user.equals(id) ? AuthorizationDecision.allow("SHARING_RECIPIENT") : refused();
        }
        if (operation == ShareOperation.CURRENT || operation == ShareOperation.HISTORY
                || operation == ShareOperation.REVOKE) {
            return management(request, operation);
        }
        if (project == null || workspace == null || id == null || id.isBlank()) return refused();

        if (operation == ShareOperation.CANCEL) {
            if (!projectPermission(user, tenant, workspace, project, "SHARE_ISSUE")) return refused();
            return relationships.optionIssuer(tenant, project, id).filter(user::equals).isPresent()
                    ? AuthorizationDecision.allow("SHARING_ISSUER") : noMatch();
        }
        if (!projectPermission(user, tenant, workspace, project, "READ")) return refused();
        if (operation == ShareOperation.TRANSFER) {
            return projectPermission(user, tenant, workspace, project, "SHARE_TRANSFER")
                    && projects.ownedBy(tenant, project, user) && users.isUsableMembership(id, tenant)
                    && activeMember(workspace, id) && !user.equals(id)
                    ? AuthorizationDecision.allow("PROJECT_TRANSFER") : refused();
        }

        var target = ShareOperation.coordinates(request).orElse(null);
        if (target == null || !workspace.equals(target.workspaceId())) return refused();
        var current = relationships.target(tenant, target.kind(), id);
        if (current.filter(target::equals).isEmpty()) {
            return operation == ShareOperation.WITHDRAW ? noMatch() : refused();
        }
        var recipient = selectors.get("recipient");
        if (recipient == null || recipient.isBlank()) return refused();
        if (operation == ShareOperation.WITHDRAW || operation == ShareOperation.REVIEW) {
            var grant = selectors.get("grant");
            if (grant == null || grant.isBlank()) return refused();
            var original = relationships.originalRecipient(tenant, user, grant, target);
            if (operation == ShareOperation.WITHDRAW) {
                return original.filter(recipient::equals).isPresent()
                        ? AuthorizationDecision.allow("SHARING_ORIGINAL_GRANTOR") : noMatch();
            }
            if (original.filter(recipient::equals).isEmpty()) return refused();
        }
        if (!users.isUsableMembership(recipient, tenant)) return refused();
        if (operation == ShareOperation.ISSUE) {
            var delegate = selectors.get("delegate");
            return delegate != null && !delegate.isBlank() && !delegate.equals(user)
                    && projectPermission(user, tenant, workspace, project, "SHARE_ISSUE")
                    && users.isUsableMembership(delegate, tenant) && activeMember(workspace, delegate)
                    && projectPermission(delegate, tenant, workspace, project, "READ")
                    ? AuthorizationDecision.allow("SHARING_ISSUE_READ") : refused();
        }
        if (operation != ShareOperation.CREATE && operation != ShareOperation.REVIEW) return refused();
        var basis = relationships.basis(tenant, target, user, recipient).orElse(null);
        if (basis == null) return refused();
        if (user.equals(basis.projectOwner())) return AuthorizationDecision.allow("SHARING_OWNER_READ");
        return basis.liveOption() != null ? AuthorizationDecision.allow("SHARING_DELEGATED_READ") : refused();
    }

    private AuthorizationDecision management(AuthorizationRequest request, ShareOperation operation) {
        var actor = request.actor();
        var tenant = actor.tenantId();
        var user = actor.actorId();
        if (!actor.roles().contains("ADMIN") || users.findById(user)
                .filter(u -> tenant.equals(u.tenantId()) && u.role() == User.UserRole.ADMIN).isEmpty()) {
            return refused();
        }
        String key = operation.managementPermission();
        boolean custody = permissionService.hasTenantPermission(user, tenant, operation.custodyPermission());
        boolean entireTenant = permissionService.hasTenantPermission(user, tenant, key);
        if (!custody && !entireTenant && !permissionService.hasAssignedPermission(user, tenant, key)) {
            return refused();
        }
        // A collection decision permits only a query constrained by this action.
        // The same live assignments must be joined before projection or counting.
        if (operation != ShareOperation.REVOKE) return AuthorizationDecision.allow("SHARING_SCOPED_LIST");
        var id = request.resource().resourceId();
        if (id == null || id.isBlank()) return refused();
        var obj = relationships.managedObject(tenant, id).orElse(null);
        if (obj == null) return noMatch();
        boolean covered = obj.orphan() ? custody : entireTenant || (activeMember(obj.workspaceId(), user)
                && projectPermission(user, tenant, obj.workspaceId(), obj.projectId(), key));
        return covered ? AuthorizationDecision.allow("SHARING_SCOPED_REVOKE") : noMatch();
    }

    private boolean activeMember(String workspace, String user) {
        return members.findByWorkspaceIdAndUserId(workspace, user)
                .filter(m -> m.status() == WorkspaceMember.MemberStatus.ACTIVE).isPresent();
    }

    private boolean projectPermission(String user, String tenant, String workspace, String project, String key) {
        return permissionService.hasPermission(user, tenant, workspace, key)
                || permissionService.hasProjectPermission(user, tenant, project, key);
    }

    private static AuthorizationDecision refused() {
        return AuthorizationDecision.deny("SHARING_DENY", "IDENTITY");
    }

    private static AuthorizationDecision noMatch() {
        return AuthorizationDecision.deny("SHARING_NOT_FOUND", "IDENTITY");
    }
}
