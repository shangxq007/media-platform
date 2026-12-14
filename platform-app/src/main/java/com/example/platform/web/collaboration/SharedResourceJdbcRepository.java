package com.example.platform.web.collaboration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Repository
public class SharedResourceJdbcRepository {

    private final JdbcTemplate jdbc;

    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public SharedResourceJdbcRepository(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    SharedResourceJdbcRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private static final String RECIPIENT_GRANTS = SharingFacts.RECIPIENT;

    SharingAuthority.Target resolve(String tenant, SharingAuthority.Kind kind, String id) {
        return jdbc.query(SharingFacts.TARGETS + """
                SELECT t.* FROM targets t WHERE t.tenant_id=? AND t.kind=? AND t.resource_id=?
                """, (r, n) -> new SharingAuthority.Target(kind, id, r.getString("id"), r.getString("workspace_id"),
                        r.getObject("source_instance", java.util.UUID.class),
                        r.getObject("share_instance", java.util.UUID.class),
                        r.getObject("share_epoch", java.util.UUID.class)), tenant, kind.name(), id)
                .stream().findFirst().orElseThrow(SharedResourceService::denied);
    }

    void save(SharedResourceGrant grant, SharingAuthority.Target target) {
        jdbc.update("""
                INSERT INTO entitlement.shared_resource_grant
                (grant_id,tenant_id,resource_type,resource_id,resource_name,resource_status,
                 shared_by_user_id,shared_with_user_id,permission,status,created_at)
                VALUES (?,?,?,?,?,'ACTIVE',?,?,'READ','ACTIVE',?)
                """, grant.grantId(), grant.tenantId(), grant.resourceType(), grant.resourceId(),
                grant.resourceName(), grant.sharedByUserId(), grant.sharedWithUserId(), Timestamp.from(grant.createdAt()));
        confirm(grant, target);
    }

    void confirm(SharedResourceGrant grant, SharingAuthority.Target target) {
        // The final statement re-evaluates the whole proof against a single
        // statement snapshot. Losing the predicate rolls back the insert.
        if (jdbc.update(SharingFacts.CONFIRM, grant.grantId(), grant.tenantId(), target.projectId(),
                target.workspaceId(), target.kind().name(), target.id(), target.instance(),
                target.projectInstance(), target.epoch(), grant.sharedByUserId(), grant.sharedWithUserId()) != 1) {
            throw SharedResourceService.denied();
        }
    }

    boolean sameInstance(String grantId, SharingAuthority.Target target) {
        return Boolean.TRUE.equals(jdbc.queryForObject(SharingFacts.TARGETS + """
                SELECT EXISTS (SELECT 1 FROM entitlement.shared_resource_grant g
                """ + SharingFacts.BOUND + " JOIN targets t ON " + SharingFacts.SAME
                + " WHERE g.grant_id=? AND t.source_instance=? AND t.share_instance=?)",
                Boolean.class, grantId, target.instance(), target.projectInstance()));
    }

    private List<SharedResourceGrant> effectiveGrants(String query, Object... parameters) {
        var rows = jdbc.query(query, this::map, parameters);
        Instant now = clock.instant();
        return rows.stream().filter(g -> g.expiresAt() == null || g.expiresAt().isAfter(now)).toList();
    }

    public List<SharedResourceGrant> findActiveForRecipient(String tenantId, String userId) {
        return effectiveGrants(RECIPIENT_GRANTS + " ORDER BY g.created_at DESC, g.grant_id", tenantId, userId);
    }

    enum Management {
        CURRENT, HISTORY, REVOKE;

        String key() { return "SHARE_" + name(); }
        String custody() { return "SHARE_CUSTODY_" + name(); }
    }

    private void requireScope(String tenant, String actor, Management action) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject(SharingFacts.TARGETS + """
                SELECT EXISTS (
                    SELECT 1 FROM roles r JOIN members m ON m.tenant_id=r.tenant_id AND m.id=r.user_id
                    WHERE m.role='ADMIN' AND m.tenant_id=? AND m.id=?
                      AND (r.permission_key=? OR
                       (r.permission_key=? AND r.project_id IS NULL AND r.workspace_id IS NULL)))
                """, Boolean.class, tenant, actor, action.key(), action.custody()))) {
            throw SharedResourceService.denied();
        }
    }

    List<SharedResourceGrant> findManaged(String tenant, String actor, boolean history) {
        var action = history ? Management.HISTORY : Management.CURRENT;
        requireScope(tenant, actor, action);
        return jdbc.query(SharingFacts.MANAGEMENT + """
                SELECT g.* FROM entitlement.shared_resource_grant g JOIN managed m ON m.grant_id=g.grant_id
                WHERE g.tenant_id=? AND (? OR g.status='ACTIVE') ORDER BY g.created_at DESC, g.grant_id
                """, this::map, actor, tenant, action.key(), action.custody(), action.custody(),
                action.key(), tenant, history);
    }

    record ExportParent(String projectId, String workspaceId, SharingAuthority.Kind kind, java.util.UUID instance) {}

    List<ExportParent> exportParents(String tenantId, String resourceId) {
        return jdbc.query("SELECT * FROM (" + SharingFacts.EXPORTS + ") s WHERE tenant_id=? AND id=?",
                (row, n) -> new ExportParent(row.getString("project_id"), row.getString("workspace_id"),
                        SharingAuthority.Kind.valueOf(row.getString("kind")),
                        row.getObject("share_instance", java.util.UUID.class)), tenantId, resourceId);
    }

    List<SharedResourceGrant> lockOwn(String tenantId, String grantorId, String grantId) {
        return jdbc.query("""
                SELECT * FROM entitlement.shared_resource_grant
                WHERE tenant_id = ? AND shared_by_user_id = ? AND grant_id = ? AND status = 'ACTIVE'
                FOR UPDATE
                """, this::map, tenantId, grantorId, grantId);
    }

    boolean revokeOwn(String tenantId, String grantorId, String grantId, SharingAuthority.Target target) {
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

    boolean revokeManaged(String tenant, String actor, String grantId) {
        var action = Management.REVOKE;
        requireScope(tenant, actor, action);
        return jdbc.update(SharingFacts.MANAGEMENT + """
                UPDATE entitlement.shared_resource_grant g SET status='REVOKED'
                WHERE g.tenant_id=? AND g.grant_id=? AND g.status='ACTIVE'
                  AND EXISTS (SELECT 1 FROM managed m WHERE m.grant_id=g.grant_id)
                """, actor, tenant, action.key(), action.custody(), action.custody(), action.key(),
                tenant, grantId) == 1;
    }

    public boolean hasActiveGrant(String tenantId, String userId, String resourceType,
                                  String resourceId, String requiredPermission) {
        return effectiveGrants(RECIPIENT_GRANTS + " AND g.resource_type = ? AND g.resource_id = ?",
                tenantId, userId, resourceType, resourceId).stream()
                .anyMatch(g -> permissionSatisfies(g.permission(), requiredPermission));
    }

    private static boolean permissionSatisfies(String grantPermission, String required) {
        if (required == null || required.isBlank() || "read".equalsIgnoreCase(required)) {
            return true;
        }
        if ("write".equalsIgnoreCase(required) || "edit".equalsIgnoreCase(required)) {
            return "WRITE".equalsIgnoreCase(grantPermission) || "ADMIN".equalsIgnoreCase(grantPermission);
        }
        if ("admin".equalsIgnoreCase(required)) {
            return "ADMIN".equalsIgnoreCase(grantPermission);
        }
        return grantPermission != null && grantPermission.equalsIgnoreCase(required);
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

    public record SharedResourceGrant(
            String grantId,
            String tenantId,
            String resourceType,
            String resourceId,
            String resourceName,
            String resourceDescription,
            String resourceStatus,
            String sharedByUserId,
            String sharedWithUserId,
            String permission,
            String status,
            Instant createdAt,
            Instant expiresAt) {}
}
