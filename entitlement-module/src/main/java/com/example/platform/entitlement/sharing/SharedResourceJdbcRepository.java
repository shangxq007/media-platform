package com.example.platform.entitlement.sharing;

import java.util.Optional;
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
        return outcomes.commit(actor, key, "CREATE", authorizedCreate, intent.type(), intent.id(),
                intent.name(), intent.recipient(), intent.permission());
    }

    @Override
    public Outcome withdrawOnce(CanonicalActor actor, String key, String grantId, Runnable authorizedWithdrawal) {
        return outcomes.commit(actor, key, "WITHDRAW", () -> {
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
        this.outcomes = new ShareOutcomes(jdbc, clock);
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
        return jdbc.query("""
                SELECT issuer_id FROM identity.share_option
                WHERE tenant_id=? AND project_id=? AND option_id=? AND withdrawn_at IS NULL
                """, (r, n) -> r.getString(1), tenant, project, optionId).stream().findFirst();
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
        jdbc.update("""
                INSERT INTO entitlement.shared_resource_grant
                (grant_id,tenant_id,resource_type,resource_id,resource_name,resource_status,
                 shared_by_user_id,shared_with_user_id,permission,status,created_at)
                VALUES (?,?,?,?,?,'ACTIVE',?,?,'READ','ACTIVE',?)
                """, grant.grantId(), grant.tenantId(), grant.resourceType(), grant.resourceId(),
                grant.resourceName(), grant.sharedByUserId(), grant.sharedWithUserId(), Timestamp.from(grant.createdAt()));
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
        return jdbc.query("SELECT * FROM (" + com.example.platform.entitlement.api.sharing.SharingSnapshot.EXPORTS + ") s WHERE tenant_id=? AND id=?",
                (row, n) -> new ExportParent(row.getString("project_id"), row.getString("workspace_id"),
                        ShareTarget.Kind.valueOf(row.getString("kind")),
                        row.getObject("share_instance", java.util.UUID.class)), tenantId, resourceId);
    }

    @Override
    public List<SharedResourceGrant> lockOwn(String tenantId, String grantorId, String grantId) {
        return jdbc.query("""
                SELECT * FROM entitlement.shared_resource_grant
                WHERE tenant_id = ? AND shared_by_user_id = ? AND grant_id = ? AND status = 'ACTIVE'
                FOR UPDATE
                """, this::map, tenantId, grantorId, grantId);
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
}
