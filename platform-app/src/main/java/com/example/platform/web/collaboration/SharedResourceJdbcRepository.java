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

    public void save(SharedResourceGrant grant) {
        int inserted = jdbc.update("""
                INSERT INTO entitlement.shared_resource_grant
                (grant_id, tenant_id, resource_type, resource_id, resource_name, resource_description,
                 resource_status, shared_by_user_id, shared_with_user_id, permission, status, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                grant.grantId(),
                grant.tenantId(),
                grant.resourceType(),
                grant.resourceId(),
                grant.resourceName(),
                grant.resourceDescription(),
                grant.resourceStatus(),
                grant.sharedByUserId(),
                grant.sharedWithUserId(),
                grant.permission(),
                grant.status(),
                Timestamp.from(grant.createdAt()),
                grant.expiresAt() != null ? Timestamp.from(grant.expiresAt()) : null);
        if (inserted != 1) {
            throw new IllegalStateException("Sharing record was not persisted");
        }
    }

    // The grant supplies delegated rights. Resource existence is tenant scoped and
    // independent of the recipient's own workspace discovery permissions.
    private static final String RECIPIENT_GRANTS = """
            SELECT g.* FROM entitlement.shared_resource_grant g
            WHERE g.tenant_id = ? AND g.shared_with_user_id = ? AND g.status = 'ACTIVE'
              AND trim(g.resource_id) <> '' AND upper(g.permission) IN ('READ', 'WRITE', 'ADMIN')
              AND (g.resource_status IS NULL OR g.resource_status = 'ACTIVE')
              AND ((g.resource_type = 'project' AND EXISTS (
                      SELECT 1 FROM identity.project p JOIN identity.workspace w
                        ON w.id = p.workspace_id AND w.tenant_id = p.tenant_id
                      WHERE p.tenant_id = g.tenant_id AND p.id = g.resource_id
                        AND p.status = 'ACTIVE' AND w.status = 'ACTIVE'))
                OR (g.resource_type = 'export' AND (
                      EXISTS (SELECT 1 FROM render.render_job j
                              WHERE j.tenant_id = g.tenant_id AND j.id = g.resource_id)
                      OR EXISTS (SELECT 1 FROM render.client_export_session e
                                 WHERE e.tenant_id = g.tenant_id AND e.id = g.resource_id))))
            """;

    private List<SharedResourceGrant> effectiveGrants(String query, Object... parameters) {
        var rows = jdbc.query(query, this::map, parameters);
        Instant now = clock.instant();
        return rows.stream().filter(g -> g.expiresAt() == null || g.expiresAt().isAfter(now)).toList();
    }

    public List<SharedResourceGrant> findActiveForRecipient(String tenantId, String userId) {
        return effectiveGrants(RECIPIENT_GRANTS + " ORDER BY g.created_at DESC, g.grant_id", tenantId, userId);
    }

    public List<SharedResourceGrant> findActiveByTenant(String tenantId) {
        return jdbc.query("""
                SELECT * FROM entitlement.shared_resource_grant
                WHERE tenant_id = ? AND status = 'ACTIVE'
                ORDER BY created_at DESC
                """,
                this::map,
                tenantId);
    }

    public List<SharedResourceGrant> findByTenant(String tenantId, boolean includeRevoked) {
        if (includeRevoked) {
            return jdbc.query(
                    "SELECT * FROM entitlement.shared_resource_grant WHERE tenant_id = ? ORDER BY created_at DESC",
                    this::map,
                    tenantId);
        }
        return findActiveByTenant(tenantId);
    }

    record ExportParent(String projectId, String workspaceId) {}

    // Match the two existing discovery sources. UNION ALL retains ambiguity when
    // two independent objects carry the same id, even under a single project.
    List<ExportParent> exportParents(String tenantId, String resourceId) {
        return jdbc.query("""
                SELECT project_id, workspace_id FROM render.client_export_session WHERE tenant_id = ? AND id = ?
                UNION ALL
                SELECT project_id, NULL FROM render.render_job WHERE tenant_id = ? AND id = ?
                """, (row, n) -> new ExportParent(row.getString("project_id"), row.getString("workspace_id")),
                tenantId, resourceId, tenantId, resourceId);
    }

    List<SharedResourceGrant> lockOwn(String tenantId, String grantorId, String grantId) {
        return jdbc.query("""
                SELECT * FROM entitlement.shared_resource_grant
                WHERE tenant_id = ? AND shared_by_user_id = ? AND grant_id = ? AND status = 'ACTIVE'
                FOR UPDATE
                """, this::map, tenantId, grantorId, grantId);
    }

    boolean revokeOwn(String tenantId, String grantorId, String grantId) {
        return jdbc.update("""
                UPDATE entitlement.shared_resource_grant SET status = 'REVOKED'
                WHERE tenant_id = ? AND shared_by_user_id = ? AND grant_id = ? AND status = 'ACTIVE'
                """, tenantId, grantorId, grantId) == 1;
    }

    boolean revokeManaged(String tenantId, String grantId) {
        return jdbc.update("""
                UPDATE entitlement.shared_resource_grant SET status = 'REVOKED'
                WHERE tenant_id = ? AND grant_id = ? AND status = 'ACTIVE'
                """, tenantId, grantId) == 1;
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
