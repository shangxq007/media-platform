package com.example.platform.entitlement.api.sharing;

/**
 * Fixed relational read projection shared only by the two transactional writers.
 * Render instance, Identity epoch and membership proofs must be rechecked in the
 * modifying statement's snapshot, never cached between SELECT and INSERT.
 * No mutation, caller-supplied identifier or permission decision is included.
 */
public final class SharingSnapshot {
    private SharingSnapshot() {}

    public static final String EXPORTS = """
            SELECT tenant_id,id,project_id,workspace_id,created_at,share_instance,'CLIENT_SESSION' AS kind
            FROM render.client_export_session
            UNION ALL
            SELECT tenant_id,id,project_id,NULL,created_at,share_instance,'RENDER_JOB'
            FROM render.render_job
            """;

    public static final String TARGETS = """
            WITH members AS NOT MATERIALIZED (
                SELECT u.tenant_id,u.id,u.role,
                       concat_ws('/',t.share_epoch,u.share_epoch,a.share_epoch) AS proof
                FROM identity."user" u
                JOIN identity.account a ON a.id=u.account_id AND a.status='ACTIVE'
                JOIN identity.tenant t ON t.id=u.tenant_id AND t.status='ACTIVE'
                WHERE u.status='ACTIVE'
            ), projects AS NOT MATERIALIZED (
                SELECT p.id,p.tenant_id,p.workspace_id,p.share_instance,p.share_epoch,p.share_owner_id,
                       w.share_epoch AS workspace_epoch
                FROM identity.project p JOIN identity.workspace w
                  ON w.id=p.workspace_id AND w.tenant_id=p.tenant_id
                WHERE p.status='ACTIVE' AND w.status='ACTIVE'
            ), sources AS NOT MATERIALIZED (
                SELECT s.*,count(*) OVER (PARTITION BY s.tenant_id,s.id) AS source_count
                FROM (%s) s
            ), targets AS NOT MATERIALIZED (
                SELECT p.*, 'PROJECT' AS kind, p.id AS resource_id, p.share_instance AS source_instance
                FROM projects p
                UNION ALL
                SELECT p.*,s.kind,s.id,s.share_instance
                FROM sources s JOIN projects p ON p.id=s.project_id AND p.tenant_id=s.tenant_id
                WHERE s.source_count=1 AND (s.kind='RENDER_JOB' OR p.workspace_id=s.workspace_id)
            ), roles AS NOT MATERIALIZED (
                SELECT a.tenant_id,a.user_id,a.workspace_id,a.project_id,k.permission_key,
                       concat_ws('/',a.share_epoch,r.share_epoch,k.share_epoch) AS proof
                FROM identity.user_role_assignment a
                JOIN identity.role_permission r ON r.role_id=a.role_id
                JOIN identity.permission k ON k.id=r.permission_id
                WHERE NOT a.scope_unresolved
            ), qualified AS NOT MATERIALIZED (
                SELECT p.tenant_id,p.id AS project_id,u.id AS user_id,r.permission_key,
                       concat_ws('/',u.proof,p.workspace_epoch,m.share_epoch,r.proof) AS proof
                FROM projects p JOIN members u ON u.tenant_id=p.tenant_id
                JOIN identity.workspace_member m ON m.workspace_id=p.workspace_id
                  AND m.user_id=u.id AND m.status='ACTIVE'
                JOIN roles r ON r.tenant_id=p.tenant_id AND r.user_id=u.id
                  AND ((r.workspace_id=p.workspace_id AND r.project_id IS NULL)
                    OR (r.workspace_id IS NULL AND r.project_id=p.id))
            )
            """.formatted(EXPORTS);

    public static final String EXACT = """
            t.tenant_id=? AND t.id=? AND t.workspace_id=? AND t.kind=? AND t.resource_id=?
            AND t.source_instance=? AND t.share_instance=? AND t.share_epoch=?
            """;
}
