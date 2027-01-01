package com.example.platform.entitlement.sharing;

import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import static com.example.platform.typedschema.jooq.generated.identity.tables.ShareOption.SHARE_OPTION;
import static com.example.platform.typedschema.jooq.generated.entitlement.tables.SharedResourceGrant.SHARED_RESOURCE_GRANT;
import com.example.platform.entitlement.api.sharing.GrantLedger;
import com.example.platform.entitlement.api.collaboration.SharedResourceGrant;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.entitlement.api.collaboration.ShareTarget;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Repository
public class SharedResourceJdbcRepository implements GrantLedger {

    private final JdbcTemplate jdbc;

    private final DSLContext db;
    private final Clock clock;
    private final ShareOutcomes outcomes;

    private static PlatformException unavailable() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Sharing scope unavailable");
    }

    @Override
    public Optional<Outcome> outcome(CanonicalActor actor, String key) {
        return outcomes.read(actor, key);
    }

    @Override
    public Outcome createOnce(CanonicalActor actor, String key, CreateIntent intent,
                              java.util.function.Supplier<String> authorizedCreate) {
        return outcomes.commit(actor, key, ShareOperation.CREATE, authorizedCreate, intent.type(), intent.id(),
                intent.name(), intent.recipient(), intent.permission());
    }

    @Override
    public Outcome withdrawOnce(CanonicalActor actor, String key, String grantId, Runnable authorizedWithdrawal) {
        return outcomes.commit(actor, key, ShareOperation.WITHDRAW, () -> {
            authorizedWithdrawal.run();
            return grantId;
        }, grantId);
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT10M")
    public void expireSharingOutcomes() {
        outcomes.purgeExpired();
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SharedResourceJdbcRepository(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    public SharedResourceJdbcRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        // Join the caller's Spring transaction for both proof statements and generated DSL.
        this.db = DSL.using(new org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy(
                java.util.Objects.requireNonNull(jdbc.getDataSource())), org.jooq.SQLDialect.POSTGRES);
        this.outcomes = new ShareOutcomes(jdbc, clock, db);
    }

    private static final String RECIPIENT_GRANTS = SharingFacts.RECIPIENT;

    @Override
    public Optional<ShareTarget> target(String tenant, ShareTarget.Kind kind, String id) {
        return jdbc.query(SharingFacts.TARGETS + """
                SELECT t.* FROM targets t WHERE t.tenant_id=? AND t.kind=? AND t.resource_id=?
                """, (r, n) -> new ShareTarget(kind, id, r.getString("id"), r.getString("workspace_id"),
                        r.getObject("source_instance", java.util.UUID.class),
                        r.getObject("share_instance", java.util.UUID.class),
                        r.getObject("share_epoch", java.util.UUID.class)), tenant, kind.name(), id)
                .stream().findFirst();
    }

    @Override
    public Optional<Basis> basis(String tenant, ShareTarget target, String grantor, String recipient) {
        return jdbc.query(SharingFacts.RELATIONSHIPS + """
                SELECT share_owner_id, option_id FROM relationships t WHERE
                """ + SharingFacts.EXACT + """
                  AND t.grantor_id=? AND t.recipient_id=? ORDER BY option_id NULLS LAST LIMIT 1
                """, (r, n) -> new Basis(r.getString(1), r.getString(2)),
                tenant, target.projectId(), target.workspaceId(), target.kind().name(), target.id(),
                target.instance(), target.projectInstance(), target.epoch(), grantor, recipient)
                .stream().findFirst();
    }

    @Override
    public Optional<String> optionIssuer(String tenant, String project, String optionId) {
        var t = SHARE_OPTION;
        return db.select(t.ISSUER_ID).from(t)
                .where(t.TENANT_ID.eq(tenant), t.PROJECT_ID.eq(project), t.OPTION_ID.eq(optionId),
                        t.WITHDRAWN_AT.isNull()).fetchOptional(t.ISSUER_ID);
    }

    @Override
    public Optional<String> originalRecipient(String tenant, String actor, String grantId, ShareTarget target) {
        return jdbc.query(SharingFacts.TARGETS + """
                SELECT b.recipient_id FROM entitlement.shared_resource_grant g
                """ + SharingFacts.BOUND + " JOIN targets t ON " + SharingFacts.SAME + """
                WHERE g.grant_id=? AND g.status='ACTIVE' AND g.shared_by_user_id=? AND
                """ + SharingFacts.EXACT, (r, n) -> r.getString(1),
                grantId, actor, tenant, target.projectId(), target.workspaceId(), target.kind().name(),
                target.id(), target.instance(), target.projectInstance(), target.epoch()).stream().findFirst();
    }

    @Override
    public Optional<ManagedObject> managedObject(String tenant, String grantId) {
        return jdbc.query(SharingFacts.TARGETS + SharingFacts.IDENTIFIED + """
                SELECT obj.id, obj.workspace_id FROM entitlement.shared_resource_grant g
                LEFT JOIN identified obj ON obj.grant_id=g.grant_id
                WHERE g.tenant_id=? AND g.grant_id=? AND g.status='ACTIVE'
                """, (r, n) -> new ManagedObject(r.getString(1), r.getString(2)), tenant, grantId)
                .stream().findFirst();
    }

    @Override
    public ShareTarget resolve(String tenant, ShareTarget.Kind kind, String id) {
        return target(tenant, kind, id).orElseThrow(SharedResourceJdbcRepository::unavailable);
    }

    @Override
    public void save(SharedResourceGrant grant, ShareTarget target) {
        var t = SHARED_RESOURCE_GRANT;
        db.insertInto(t, t.GRANT_ID, t.TENANT_ID, t.RESOURCE_TYPE, t.RESOURCE_ID, t.RESOURCE_NAME,
                        t.RESOURCE_STATUS, t.SHARED_BY_USER_ID, t.SHARED_WITH_USER_ID, t.PERMISSION, t.STATUS, t.CREATED_AT)
                .values(grant.grantId(), grant.tenantId(), grant.resourceType(), grant.resourceId(), grant.resourceName(),
                        "ACTIVE", grant.sharedByUserId(), grant.sharedWithUserId(), "READ", "ACTIVE",
                        Timestamp.from(grant.createdAt()).toLocalDateTime()).execute();
        confirm(grant, target);
    }

    @Override
    public void confirm(SharedResourceGrant grant, ShareTarget target) {
        // The final statement re-evaluates the whole proof against a single
        // statement snapshot. Losing the predicate rolls back the insert.
        if (jdbc.update(SharingFacts.CONFIRM, grant.grantId(), grant.tenantId(), target.projectId(),
                target.workspaceId(), target.kind().name(), target.id(), target.instance(),
                target.projectInstance(), target.epoch(), grant.sharedByUserId(), grant.sharedWithUserId()) != 1) {
            throw unavailable();
        }
    }

    private List<SharedResourceGrant> effectiveGrants(String query, Object... parameters) {
        var rows = jdbc.query(query, this::map, parameters);
        Instant now = clock.instant();
        return rows.stream().filter(g -> g.expiresAt() == null || g.expiresAt().isAfter(now)).toList();
    }

    public List<SharedResourceGrant> findActiveForRecipient(String tenantId, String userId) {
        return effectiveGrants(RECIPIENT_GRANTS + " ORDER BY g.created_at DESC, g.grant_id", tenantId, userId);
    }

    @Override
    public List<SharedResourceGrant> findManaged(String tenant, String actor, boolean current, boolean history) {
        var live = ShareOperation.CURRENT;
        var past = ShareOperation.HISTORY;
        return jdbc.query(SharingFacts.MANAGEMENT + """
                SELECT g.* FROM entitlement.shared_resource_grant g JOIN managed m ON m.grant_id=g.grant_id
                WHERE g.tenant_id=? ORDER BY g.created_at DESC, g.grant_id
                """, this::map, live.managementPermission(), live.custodyPermission(), current,
                past.managementPermission(), past.custodyPermission(), history, actor, tenant, tenant);
    }

    @Override
    public List<ExportParent> exportParents(String tenantId, String resourceId) {
        return jdbc.query("SELECT * FROM (" + SharingFacts.EXPORTS + ") s WHERE tenant_id=? AND id=?",
                (row, n) -> new ExportParent(row.getString("project_id"), row.getString("workspace_id"),
                        ShareTarget.Kind.valueOf(row.getString("kind")),
                        row.getObject("share_instance", java.util.UUID.class)), tenantId, resourceId);
    }

    @Override
    public List<SharedResourceGrant> lockOwn(String tenantId, String grantorId, String grantId) {
        var t = SHARED_RESOURCE_GRANT;
        return db.select(t.fields()).from(t)
                .where(t.TENANT_ID.eq(tenantId), t.SHARED_BY_USER_ID.eq(grantorId),
                        t.GRANT_ID.eq(grantId), t.STATUS.eq("ACTIVE"))
                .forUpdate().fetch(r -> new SharedResourceGrant(r.get(t.GRANT_ID), r.get(t.TENANT_ID),
                        r.get(t.RESOURCE_TYPE), r.get(t.RESOURCE_ID), r.get(t.RESOURCE_NAME),
                        r.get(t.RESOURCE_DESCRIPTION), r.get(t.RESOURCE_STATUS), r.get(t.SHARED_BY_USER_ID),
                        r.get(t.SHARED_WITH_USER_ID), r.get(t.PERMISSION), r.get(t.STATUS),
                        Timestamp.valueOf(r.get(t.CREATED_AT)).toInstant(),
                        r.get(t.EXPIRES_AT) == null ? null : Timestamp.valueOf(r.get(t.EXPIRES_AT)).toInstant()));
    }

    @Override
    public boolean revokeOwn(String tenantId, String grantorId, String grantId, ShareTarget target) {
        return jdbc.update(SharingFacts.TARGETS + """
                UPDATE entitlement.shared_resource_grant x SET status='REVOKED'
                WHERE x.tenant_id=? AND x.shared_by_user_id=? AND x.grant_id=? AND x.status='ACTIVE'
                  AND EXISTS (SELECT 1 FROM entitlement.shared_resource_grant g
                """ + SharingFacts.BOUND + " JOIN targets t ON " + SharingFacts.SAME + """
                  WHERE g.grant_id=x.grant_id AND t.source_instance=? AND t.share_instance=?
                    AND EXISTS (SELECT 1 FROM qualified q WHERE q.user_id=x.shared_by_user_id
                     AND q.project_id=t.id AND q.tenant_id=t.tenant_id AND q.permission_key='READ'))
                """, tenantId, grantorId, grantId, target.instance(), target.projectInstance()) == 1;
    }

    @Override
    public Optional<ManagedObject> revokeManaged(String tenant, String actor, String grantId) {
        var action = ShareOperation.REVOKE;
        return jdbc.query(SharingFacts.MANAGEMENT + """
                UPDATE entitlement.shared_resource_grant g SET status='REVOKED'
                FROM managed m WHERE m.grant_id=g.grant_id AND g.tenant_id=? AND g.grant_id=? AND g.status='ACTIVE'
                RETURNING m.project_id,m.workspace_id
                """, (r, n) -> new ManagedObject(r.getString(1), r.getString(2)),
                action.managementPermission(), action.custodyPermission(), true, null, null, false,
                actor, tenant, tenant, grantId).stream().findFirst();
    }

    @Override
    public List<String> activePermissions(String tenantId, String userId, String resourceType, String resourceId) {
        return effectiveGrants(RECIPIENT_GRANTS + " AND g.resource_type = ? AND g.resource_id = ?",
                tenantId, userId, resourceType, resourceId).stream().map(SharedResourceGrant::permission).toList();
    }

    private SharedResourceGrant map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp expires = rs.getTimestamp("expires_at");
        return new SharedResourceGrant(
                rs.getString("grant_id"),
                rs.getString("tenant_id"),
                rs.getString("resource_type"),
                rs.getString("resource_id"),
                rs.getString("resource_name"),
                rs.getString("resource_description"),
                rs.getString("resource_status"),
                rs.getString("shared_by_user_id"),
                rs.getString("shared_with_user_id"),
                rs.getString("permission"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                expires != null ? expires.toInstant() : null);
    }

    @Override
    public boolean issueReadOption(CanonicalActor issuer, ShareTarget target, String delegate,
                                   String recipient, Instant expiresAt, String option) {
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
        return count == 1;
    }

    @Override
    public boolean withdrawReadOption(CanonicalActor issuer, String projectId, String optionId) {
        return jdbc.update(SharingFacts.TARGETS + """
                UPDATE identity.share_option o SET withdrawn_at=clock_timestamp()
                WHERE o.tenant_id=? AND o.project_id=? AND o.issuer_id=? AND o.option_id=?
                  AND o.withdrawn_at IS NULL AND EXISTS (
                    SELECT 1 FROM qualified i WHERE i.tenant_id=o.tenant_id AND i.project_id=o.project_id
                      AND i.user_id=o.issuer_id AND i.permission_key='SHARE_ISSUE')
                """, issuer.tenantId(), projectId, issuer.actorId(), optionId) == 1;
    }
}
