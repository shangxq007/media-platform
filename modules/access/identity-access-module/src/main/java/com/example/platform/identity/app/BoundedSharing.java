package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.sharing.GrantLedger;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** Internal issue and withdrawal commands. GrantLedger owns the protected mutation. */
@Service
public class BoundedSharing {
    private final GrantLedger ledger;
    private final CanonicalActorResolver actors;
    private final AuthorizationDecisionPort authorization;

    public BoundedSharing(GrantLedger ledger, CanonicalActorResolver actors, AuthorizationDecisionPort authorization) {
        this.ledger = ledger;
        this.actors = actors;
        this.authorization = authorization;
    }

    private static PlatformException denied() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Share option unavailable");
    }

    private CanonicalActor actor() {
        return actors.resolveCurrentActor().filter(a -> a.actorType() == ActorType.USER
                && a.tenantId() != null && a.tenantId().equals(TenantContext.get())).orElseThrow(BoundedSharing::denied);
    }

    @Transactional
    public String issueRead(ShareTarget target, String delegate, String recipient, Instant expiresAt) {
        var issuer = actor();

        if (issuer.actorId().equals(delegate) || expiresAt == null || !expiresAt.isAfter(Instant.now())) throw denied();
        SharedResourceService.require(authorization.decide(
                ShareOperation.ISSUE.on(issuer, target, recipient, null, delegate)));
        var option = UUID.randomUUID().toString();
        if (!ledger.issueReadOption(issuer, target, delegate, recipient, expiresAt, option)) throw denied();
        return option;
    }

    @Transactional
    public boolean withdrawOption(String projectId, String optionId) {
        var issuer = actor();
        var decision = authorization.decide(ShareOperation.CANCEL.inProject(issuer, projectId, optionId));
        if (!decision.allowed() && "SHARING_NOT_FOUND".equals(decision.reasonCode())) return false;
        SharedResourceService.require(decision);
        return ledger.withdrawReadOption(issuer, projectId, optionId);
    }
}
