package com.example.platform.identity.app;

import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.sharing.SharingSnapshot;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/** Internal issue and withdrawal commands. Only this service writes share options. */
@Service
public class BoundedSharing {
    private final JdbcTemplate jdbc;
    private final CanonicalActorResolver actors;
    private final AuthorizationDecisionPort authorization;

    public BoundedSharing(JdbcTemplate jdbc, CanonicalActorResolver actors, AuthorizationDecisionPort authorization) {
        this.jdbc = jdbc;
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
        int count = jdbc.update(SharingSnapshot.TARGETS + """
                INSERT INTO identity.share_option
                    (option_id,tenant_id,workspace_id,project_id,project_instance,project_epoch,
                     source_kind,resource_id,source_instance,issuer_id,delegate_id,recipient_id,
                     issuer_proof,delegate_proof,recipient_proof,expires_at)
                SELECT ?,t.tenant_id,t.workspace_id,t.id,t.share_instance,t.share_epoch,t.kind,
                       t.resource_id,t.source_instance,i.user_id,d.user_id,r.id,
                       concat_ws('/',i.proof,ir.proof),d.proof,r.proof,?
                FROM targets t
                JOIN qualified i ON i.tenant_id=t.tenant_id AND i.project_id=t.id
                  AND i.user_id=? AND i.permission_key='SHARE_ISSUE'
                JOIN qualified ir ON ir.tenant_id=t.tenant_id AND ir.project_id=t.id
                  AND ir.user_id=i.user_id AND ir.permission_key='READ'
                JOIN qualified d ON d.tenant_id=t.tenant_id AND d.project_id=t.id
                  AND d.user_id=? AND d.permission_key='READ'
                JOIN members r ON r.tenant_id=t.tenant_id AND r.id=?
                WHERE
                """ + SharingSnapshot.EXACT + " ORDER BY i.proof, ir.proof, d.proof LIMIT 1",
                option, Timestamp.from(expiresAt), issuer.actorId(), delegate, recipient, issuer.tenantId(),
                target.projectId(), target.workspaceId(), target.kind().name(), target.id(),
                target.instance(), target.projectInstance(), target.epoch());
        if (count != 1) throw denied();
        return option;
    }

    @Transactional
    public boolean withdrawOption(String projectId, String optionId) {
        var issuer = actor();
        var decision = authorization.decide(ShareOperation.CANCEL.inProject(issuer, projectId, optionId));
        if (!decision.allowed() && "SHARING_NOT_FOUND".equals(decision.reasonCode())) return false;
        SharedResourceService.require(decision);
        return jdbc.update(SharingSnapshot.TARGETS + """
                UPDATE identity.share_option o SET withdrawn_at=clock_timestamp()
                WHERE o.tenant_id=? AND o.project_id=? AND o.issuer_id=? AND o.option_id=?
                  AND o.withdrawn_at IS NULL AND EXISTS (
                    SELECT 1 FROM qualified i WHERE i.tenant_id=o.tenant_id AND i.project_id=o.project_id
                      AND i.user_id=o.issuer_id AND i.permission_key='SHARE_ISSUE')
                """, issuer.tenantId(), projectId, issuer.actorId(), optionId) == 1;
    }
}
