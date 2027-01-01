package com.example.platform.web.prompt;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.prompt.PromptVersionAccess;
import com.example.platform.shared.authorization.*;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.stereotype.Component;

/** Global catalog: no project or workspace from the caller can expand the edit scope. */
@Component
final class AuthenticatedPromptVersions implements PromptVersionAccess {
    private static final AuthorizationAction EDIT = new AuthorizationAction(
            "prompt.template.manage", AuthorizationResourceType.GENERIC, "Manage prompt templates");
    private final CanonicalActorResolver actors;
    private final AuthorizationDecisionPort decisions;

    AuthenticatedPromptVersions(CanonicalActorResolver actors, AuthorizationDecisionPort decisions) {
        this.actors = actors;
        this.decisions = decisions;
    }

    @Override
    public CanonicalActor requireReader() {
        var actor = actors.resolveCurrentActor().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authenticated member required"));
        if (actor.actorType() != ActorType.USER || actor.actorId().isBlank()
                || actor.tenantId() == null || actor.tenantId().isBlank()
                || !actor.tenantId().equals(TenantContext.get())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Prompt identity unavailable");
        }
        return actor;
    }

    @Override
    public CanonicalActor requireEditor(String resource) {
        var actor = requireReader();
        var decision = decisions.decide(new AuthorizationRequest(actor, EDIT,
                new AuthorizableResourceRef(EDIT.resourceType(), resource, actor.tenantId(), null, null),
                new AuthorizationContext("web")));
        if ("RBAC_ERROR".equals(decision.reasonCode())) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Prompt authorization unavailable");
        }
        if (!decision.allowed()) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Prompt editing denied");
        }
        return actor;
    }
}
