package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.CollaborationAccessPort;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.shared.web.TenantContext;
import org.springframework.stereotype.Component;

@Component
public class SharedResourceCollaborationAccessAdapter implements CollaborationAccessPort {
    private final CanonicalActorResolver actors;
    private final AuthorizationDecisionPort authorization;

    private final WorkspaceService workspaces;

    public SharedResourceCollaborationAccessAdapter(WorkspaceService workspaces, CanonicalActorResolver actors, AuthorizationDecisionPort authorization) {
        this.workspaces = workspaces;
        this.actors = actors;
        this.authorization = authorization;
    }

    @Override
    public boolean canPreviewMember(String tenantId, String workspaceId, String userId) {
        if (tenantId == null || !tenantId.equals(TenantContext.get()) || userId == null || workspaceId == null)
            return false;
        workspaces.requireMemberPreview(workspaceId, userId);
        return true;
    }

    @Override
    public boolean hasSharedAccess(String tenantId, String userId, String resourceType,
                                   String resourceId, String action) {
        if (tenantId == null || !tenantId.equals(TenantContext.get()) || userId == null
                || resourceType == null || resourceId == null || action == null) return false;
        var actor = actors.resolveCurrentActor();
        if (actor.isEmpty()) return false;
        var decision = authorization.decide(ShareOperation.match(
                actor.get(), tenantId, userId, resourceType, resourceId, action));
        if ("RBAC_ERROR".equals(decision.reasonCode())) SharedResourceService.require(decision);
        return decision.allowed();
    }
}
