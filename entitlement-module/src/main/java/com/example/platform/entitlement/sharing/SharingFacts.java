package com.example.platform.entitlement.sharing;

/**
 * Relational proof used by the writer and both effective readers. Epochs
 * identify exactly one supporting role path. Regranting a role, replacing an
 * instance or issuing another option cannot silently repair an older proof.
 */
final class SharingFacts {
    private SharingFacts() {}

    // PostgreSQL proof CTEs must share one modifying-statement snapshot.
    // NOT MATERIALIZED keeps scope predicates pushable into each proof path.
    // Historical client sessions can only veto an ambiguous identifier.
    // They never establish a share target or authorize file retrieval.
    static final String EXPORTS = """
            SELECT j.tenant_id,j.id,j.project_id,NULL::varchar AS workspace_id,
                   j.created_at,j.share_instance,'RENDER_JOB' AS kind
            FROM render.render_job j
            WHERE NOT EXISTS (
                SELECT 1 FROM render.client_export_session historical
                WHERE historical.tenant_id=j.tenant_id AND historical.id=j.id
            )
            """;

    static final String TARGETS = """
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
                WHERE s.source_count=1 AND s.kind='RENDER_JOB'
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

    static final String EXACT = """
            t.tenant_id=? AND t.id=? AND t.workspace_id=? AND t.kind=? AND t.resource_id=?
            AND t.source_instance=? AND t.share_instance=? AND t.share_epoch=?
            """;
    static final String RELATIONSHIPS = TARGETS + """
            , relationships AS NOT MATERIALIZED (
                SELECT t.*,g.user_id AS grantor_id,g.proof AS grantor_proof,
                       r.id AS recipient_id,r.proof AS recipient_proof,o.option_id
                FROM targets t
                JOIN qualified g ON g.tenant_id=t.tenant_id AND g.project_id=t.id AND g.permission_key='READ'
                JOIN members r ON r.tenant_id=t.tenant_id
                LEFT JOIN identity.share_option o ON g.user_id IS DISTINCT FROM t.share_owner_id
                  AND o.tenant_id=t.tenant_id AND o.workspace_id=t.workspace_id AND o.project_id=t.id
                  AND o.project_instance=t.share_instance AND o.project_epoch=t.share_epoch
                  AND o.source_kind=t.kind AND o.resource_id=t.resource_id AND o.source_instance=t.source_instance
                  AND o.delegate_id=g.user_id AND o.delegate_proof=g.proof
                  AND o.recipient_id=r.id AND o.recipient_proof=r.proof
                  AND o.withdrawn_at IS NULL AND o.issued_at<=clock_timestamp() AND o.expires_at>clock_timestamp()
                  AND EXISTS (SELECT 1 FROM qualified i WHERE i.tenant_id=t.tenant_id AND i.project_id=t.id
                    AND i.user_id=o.issuer_id AND i.permission_key='SHARE_ISSUE'
                    AND EXISTS (SELECT 1 FROM qualified ir WHERE ir.tenant_id=i.tenant_id AND ir.project_id=i.project_id
                      AND ir.user_id=i.user_id AND ir.permission_key='READ'
                      AND concat_ws('/',i.proof,ir.proof)=o.issuer_proof))
            )
            """;

    // A write or read may only consume a basis still present in its own snapshot.
    static final String CONDITIONS = RELATIONSHIPS + """
            , eligible AS NOT MATERIALIZED (
                SELECT * FROM relationships WHERE share_owner_id=grantor_id OR option_id IS NOT NULL
            )
            """;

    static final String BOUND = """
            JOIN LATERAL (SELECT * FROM entitlement.share_confirmation c
                          WHERE c.grant_id=g.grant_id ORDER BY c.revision DESC LIMIT 1) b
              ON b.tenant_id=g.tenant_id AND b.grantor_id=g.shared_by_user_id
             AND b.recipient_id=g.shared_with_user_id AND b.resource_id=g.resource_id
             AND g.resource_type=CASE WHEN b.source_kind='PROJECT' THEN 'project' ELSE 'export' END
             AND upper(g.permission)='READ'
            """;

    static final String SAME = """
            t.tenant_id=b.tenant_id AND t.workspace_id=b.workspace_id AND t.id=b.project_id
            AND t.share_instance=b.project_instance AND t.kind=b.source_kind
            AND t.resource_id=b.resource_id AND t.source_instance=b.source_instance
            """;

    static final String RECIPIENT = CONDITIONS + """
            SELECT g.* FROM entitlement.shared_resource_grant g
            """ + BOUND + " JOIN eligible t ON " + SAME + """
             AND t.grantor_id=b.grantor_id AND t.grantor_proof=b.grantor_proof
             AND t.recipient_id=b.recipient_id AND t.recipient_proof=b.recipient_proof
             AND t.share_epoch=b.project_epoch AND t.option_id IS NOT DISTINCT FROM b.option_id
            WHERE g.tenant_id=? AND g.shared_with_user_id=? AND g.status='ACTIVE'
              AND (g.resource_status IS NULL OR g.resource_status='ACTIVE')
              AND (g.expires_at IS NULL OR g.expires_at>clock_timestamp())
            """;

    static final String CONFIRM = CONDITIONS + """
            INSERT INTO entitlement.share_confirmation
                (grant_id,tenant_id,workspace_id,project_id,project_instance,project_epoch,
                 source_kind,resource_id,source_instance,grantor_id,recipient_id,grantor_proof,recipient_proof,option_id)
            SELECT ?, t.tenant_id,t.workspace_id,t.id,t.share_instance,t.share_epoch,
                   t.kind,t.resource_id,t.source_instance,t.grantor_id,t.recipient_id,
                   t.grantor_proof,t.recipient_proof,t.option_id
            FROM eligible t WHERE""" + " " + EXACT + """
              AND t.grantor_id=? AND t.recipient_id=?
            ORDER BY t.option_id,t.grantor_proof LIMIT 1
            """;

    static final String IDENTIFIED = """
            , identified AS (
                SELECT g.grant_id,t.id,t.workspace_id FROM entitlement.shared_resource_grant g
            """ + BOUND + """
                JOIN targets t ON %s
            )
            """.formatted(SAME);

    // Administrative reach is recalculated for the requested action, including
    // on UPDATE. Unknown or replaced instances require tenant custody.
    static final String MANAGEMENT = TARGETS + IDENTIFIED + """
            , modes(state,ordinary,custody,enabled) AS (
                VALUES ('ACTIVE',?::text,?::text,?::boolean),('REVOKED',?::text,?::text,?::boolean)
            ), scopes AS (
                SELECT r.*,m.state,m.custody FROM roles r
                JOIN members u ON u.tenant_id=r.tenant_id AND u.id=r.user_id
                JOIN modes m ON m.enabled AND (r.permission_key=m.ordinary
                    OR (r.permission_key=m.custody AND r.project_id IS NULL AND r.workspace_id IS NULL))
                WHERE u.id=? AND u.tenant_id=? AND u.role='ADMIN'
            ), managed AS (
                SELECT g.grant_id,obj.id AS project_id,obj.workspace_id FROM entitlement.shared_resource_grant g
                LEFT JOIN identified obj ON obj.grant_id=g.grant_id
                WHERE EXISTS (SELECT 1 FROM scopes s WHERE s.tenant_id=g.tenant_id AND s.state=g.status
                  AND CASE WHEN obj.id IS NULL THEN s.permission_key=s.custody
                      ELSE s.permission_key<>s.custody AND (
                          (s.project_id IS NULL AND s.workspace_id IS NULL)
                          OR ((s.project_id=obj.id AND s.workspace_id IS NULL
                              OR s.workspace_id=obj.workspace_id AND s.project_id IS NULL)
                            AND EXISTS (SELECT 1 FROM identity.workspace_member m
                                WHERE m.user_id=s.user_id AND m.workspace_id=obj.workspace_id AND m.status='ACTIVE')))
                      END)
            )
            """;
}
