package com.example.platform.web.collaboration;

import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.*;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Internal issue and withdrawal commands. Only this service writes share options. */
@Service
public class BoundedSharing implements SharingAuthority {
    private static final AuthorizationAction ISSUE =
            new AuthorizationAction("SHARE_ISSUE", AuthorizationResourceType.PROJECT, "Issue a bounded READ option");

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

    private void requireIssuer(CanonicalActor actor, String projectId) {
        var decision = authorization.decide(new AuthorizationRequest(actor, ISSUE,
                new AuthorizableResourceRef(AuthorizationResourceType.PROJECT, projectId, actor.tenantId(), projectId, null),
                new AuthorizationContext("share-option", null, Map.of())));
        if ("RBAC_ERROR".equals(decision.reasonCode())) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Authorization unavailable");
        }
        if (!decision.allowed()) throw denied();
    }

    @Override
    public boolean permits(CanonicalActor actor, Target target, String recipient, String permission) {
        if (!"READ".equals(permission) || !actor.equals(actor())) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject(SharingFacts.CONDITIONS
                + " SELECT EXISTS (SELECT 1 FROM eligible t WHERE " + SharingFacts.EXACT
                + " AND t.grantor_id=? AND t.recipient_id=?)", Boolean.class,
                actor.tenantId(), target.projectId(), target.workspaceId(), target.kind().name(), target.id(),
                target.instance(), target.projectInstance(), target.epoch(), actor.actorId(), recipient));
    }

    @Transactional
    public String issueRead(Target target, String delegate, String recipient, Instant expiresAt) {
        var issuer = actor();
        requireIssuer(issuer, target.projectId());
        if (issuer.actorId().equals(delegate) || expiresAt == null || !expiresAt.isAfter(Instant.now())) throw denied();
        var option = UUID.randomUUID().toString();
        int count = jdbc.update(SharingFacts.TARGETS + """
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
                """ + SharingFacts.EXACT + " ORDER BY i.proof, ir.proof, d.proof LIMIT 1",
                option, Timestamp.from(expiresAt), issuer.actorId(), delegate, recipient, issuer.tenantId(),
                target.projectId(), target.workspaceId(), target.kind().name(), target.id(),
                target.instance(), target.projectInstance(), target.epoch());
        if (count != 1) throw denied();
        return option;
    }

    @Transactional
    public boolean withdrawOption(String projectId, String optionId) {
        var issuer = actor();
        requireIssuer(issuer, projectId);
        return jdbc.update(SharingFacts.TARGETS + """
                UPDATE identity.share_option o SET withdrawn_at=clock_timestamp()
                WHERE o.tenant_id=? AND o.project_id=? AND o.issuer_id=? AND o.option_id=?
                  AND o.withdrawn_at IS NULL AND EXISTS (
                    SELECT 1 FROM qualified i WHERE i.tenant_id=o.tenant_id AND i.project_id=o.project_id
                      AND i.user_id=o.issuer_id AND i.permission_key='SHARE_ISSUE')
                """, issuer.tenantId(), projectId, issuer.actorId(), optionId) == 1;
    }
}
