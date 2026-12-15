package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.entitlement.api.collaboration.SharingRelationships;
import com.example.platform.shared.authorization.AuthorizationResourceType;
import com.example.platform.identity.domain.User;
import com.example.platform.identity.domain.WorkspaceMember;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.web.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Canonical authorization decision port backed by the existing RBAC authority
 * ({@link PermissionService#hasPermission}).
 *
 * <p>Implements the bounded security closed loop (APPD-CHV1):</p>
 * <ol>
 *   <li><strong>Layer 0 — tenant default-deny:</strong> the actor's tenant must equal
 *       the resource's tenant. Cross-tenant is DENY regardless of role/entitlement/
 *       flag/capability (AR-AUTH-008). {@link ActorType#SYSTEM} is NOT a universal
 *       implicit allow — it is denied here unless an explicit system policy grants it.</li>
 *   <li><strong>Layer 1 — RBAC:</strong> the actor's permission key (from the typed
 *       {@link com.example.platform.shared.authorization.AuthorizationAction}) is
 *       evaluated via the existing {@code PermissionService}. This is the single RBAC
 *       primitive; no second RBAC authority is introduced.</li>
 * </ol>
 *
 * <p>Sharing additionally resolves the subject, object, recipient and
 * relationship for the exact operation. A raw role permission cannot grant it.</p>
 *
 * <p>This decision is INDEPENDENT of the separate Entitlement → FeatureFlag →
 * Capability → Quota composition — those never grant authorization here
 * (AR-AUTH-003/004/005).</p>
 */
@Service
public class RbacAuthorizationDecisionPort implements AuthorizationDecisionPort {

    private static final Logger log = LoggerFactory.getLogger(RbacAuthorizationDecisionPort.class);

    private final PermissionService permissionService;
    private final ProjectRepository projects;
    private final com.example.platform.identity.infrastructure.WorkspaceRepository workspaces;
    private final com.example.platform.identity.infrastructure.WorkspaceMemberRepository members;
    private final UserRepository users;
    private final SharingRelationships relationships;

    public RbacAuthorizationDecisionPort(PermissionService permissionService, ProjectRepository projects,
            com.example.platform.identity.infrastructure.WorkspaceRepository workspaces,
            com.example.platform.identity.infrastructure.WorkspaceMemberRepository members, UserRepository users,
            SharingRelationships relationships) {
        this.relationships = java.util.Objects.requireNonNull(relationships);
        this.permissionService = permissionService;
        this.projects=projects;this.workspaces=workspaces;this.members=members;this.users=users;
    }

    @Override
    public AuthorizationDecision decide(AuthorizationRequest request) {
        // Layer 0 — tenant boundary default deny.
        if (!tenantsMatch(request)) {
            return AuthorizationDecision.deny("TENANT_BOUNDARY", "TENANT_BOUNDARY",
                    "actor tenant does not match resource tenant");
        }

        String workspaceId;
        try { workspaceId = resolveWorkspaceId(request); }
        catch (UnavailableScope denied) {
            return AuthorizationDecision.deny("RESOURCE_SCOPE", "IDENTITY", "Resource scope unavailable");
        } catch (RuntimeException failedRead) {
            // A missing relationship and an unreadable relationship are both fail-closed.
            // Only the former is a definitive result for discovery.
            return AuthorizationDecision.deny("RBAC_ERROR", "IDENTITY", "Authorization evaluation failed");
        }

        // Sharing operations never fall back to a raw grant or the SYSTEM policy.
        String key = request.action().permissionKey();
        if (key.startsWith("SHARE_")) return refused();
        if (key.startsWith("sharing.")) {
            try {
                return sharing(request, workspaceId);
            } catch (RuntimeException unavailable) {
                return AuthorizationDecision.deny("RBAC_ERROR", "IDENTITY", "Sharing facts unavailable");
            }
        }

        // SYSTEM is not a universal implicit allow; require explicit policy.
        if (request.actor().isSystem()) {
            if (!systemExplicitlyAuthorized(request)) {
                return AuthorizationDecision.deny("SYSTEM_NOT_AUTHORIZED", "RBAC",
                        "SYSTEM actor has no explicit authorization policy for this action");
            }
            return AuthorizationDecision.allow("SYSTEM_POLICY");
        }

        // Layer 1 — RBAC via the existing permission authority.
        String userId = request.actor().actorId();

        String permissionKey = request.action().permissionKey();

        boolean permitted;
        try {
            permitted = workspaceId == null
                    ? permissionService.hasTenantPermission(userId, request.resource().tenantId(), permissionKey)
                    : permissionService.hasPermission(userId, request.resource().tenantId(), workspaceId, permissionKey);
            String projectId=request.resource().projectId();
            if(projectId!=null) permitted = permitted || permissionService.hasProjectPermission(userId,request.resource().tenantId(),projectId,permissionKey);
        } catch (Exception e) {
            log.warn("RBAC evaluation failed for user={} permission={}: {}", userId, permissionKey, e.getMessage());
            // Fail closed.
            return AuthorizationDecision.deny("RBAC_ERROR", "RBAC", "authorization evaluation failed");
        }

        if (permitted) {
            return AuthorizationDecision.allow("RBAC");
        }
        return AuthorizationDecision.deny("RBAC_DENY", "RBAC",
                "actor lacks permission: " + permissionKey);
    }

    private AuthorizationDecision sharing(AuthorizationRequest request, String workspace) {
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

    private boolean tenantsMatch(AuthorizationRequest request) {
        String actorTenant = request.actor().tenantId();
        String resourceTenant = request.resource().tenantId();
        if (actorTenant == null || resourceTenant == null) {
            return false;
        }
        return actorTenant.equals(resourceTenant);
    }

    private static final class UnavailableScope extends RuntimeException {}

    /** Resolve actual resource relationships. A missing Workspace is never a tenant/Project alias. */
    private String resolveWorkspaceId(AuthorizationRequest request) {
        String tenant = request.resource().tenantId();
        String workspace = request.context().workspaceId();
        String project = request.resource().projectId();
        if(project == null && request.resource().resourceType() == com.example.platform.shared.authorization.AuthorizationResourceType.PROJECT)
            project = request.resource().resourceId();
        if(project != null) {
            if(request.resource().resourceType()==com.example.platform.shared.authorization.AuthorizationResourceType.PROJECT
                    &&request.resource().resourceId()!=null&&!project.equals(request.resource().resourceId()))throw new UnavailableScope();
            var resource=projects.findByIdAndTenant(project,tenant).orElseThrow(UnavailableScope::new);
            if(resource.status()!=com.example.platform.identity.domain.Project.ProjectStatus.ACTIVE || resource.workspaceId()==null)throw new UnavailableScope();
            if(workspace!=null&&!workspace.equals(resource.workspaceId()))throw new UnavailableScope();
            workspace=resource.workspaceId();
        }
        if(request.actor().actorType()==ActorType.USER) {
            if(!users.isUsableMembership(request.actor().actorId(),tenant))throw new UnavailableScope();
        }
        if(workspace!=null) {
            workspaces.findById(workspace).filter(w->tenant.equals(w.tenantId())&&w.status()==com.example.platform.identity.domain.Workspace.WorkspaceStatus.ACTIVE).orElseThrow(UnavailableScope::new);
            if(request.actor().actorType()==ActorType.USER)
                members.findByWorkspaceIdAndUserId(workspace,request.actor().actorId())
                        .filter(m->m.status()==com.example.platform.identity.domain.WorkspaceMember.MemberStatus.ACTIVE).orElseThrow(UnavailableScope::new);
        }
        return workspace;
    }

    /**
     * Explicit system-action/resource policy. For this slice, SYSTEM actors are only
     * authorized for a bounded, registered set of internal actions. The absence of a
     * matching policy means DENY (never implicit allow).
     */
    private boolean systemExplicitlyAuthorized(AuthorizationRequest request) {
        String key = request.action().permissionKey();
        return key != null && key.startsWith("system.");
    }
}
