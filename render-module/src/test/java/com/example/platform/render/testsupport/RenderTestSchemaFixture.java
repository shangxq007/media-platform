package com.example.platform.render.testsupport;

import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import org.jooq.DSLContext;

/** Fixtures for a single controlled PG18 class. The launcher owns the database and migrations. */
public final class RenderTestSchemaFixture {
    public static final String SERVER_ACTOR = "server:test-actor";

    private RenderTestSchemaFixture() {}

    /** Creates the trusted ownership row required by every canonical Timeline test project. */
    public static void insertCanonicalProject(DSLContext dsl, String tenantId, String projectId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId required");
        }
        if (projectId == null || projectId.isBlank() || projectId.length() > 64) {
            throw new IllegalArgumentException("projectId must be 1..64 characters");
        }
        dsl.execute("insert into identity.tenant (id, name, created_at) values (?, ?, now()) "
                        + "on conflict (id) do nothing", tenantId, tenantId);
        dsl.execute("insert into identity.project (id, tenant_id, name, status, created_at) "
                        + "values (?, ?, ?, 'ACTIVE', now())",
                projectId, tenantId, projectId);
    }

    /**
     * Seeds an owned immutable revision for tests whose subject is a dependent row store.
     * This is fixture construction only; production revisions must use the canonical writer.
     */
    public static void insertCanonicalRevisionFixture(
            DSLContext dsl, String tenantId, String projectId, String revisionId) {
        String snapshotId = "fixture-snap-" + revisionId;
        dsl.execute("insert into timeline.timeline_snapshot "
                        + "(id, project_id, tenant_id, payload_json) values (?, ?, ?, '{}')",
                snapshotId, projectId, tenantId);
        dsl.execute("insert into timeline.timeline_revision "
                        + "(id, project_id, tenant_id, revision_number, snapshot_id, "
                        + "internal_revision, content_hash, source, created_at) "
                        + "values (?, ?, ?, 1, ?, 1, ?, 'fixture', current_timestamp)",
                revisionId, projectId, tenantId, snapshotId, "fixture-digest-" + revisionId);
    }

    public static void truncate(DSLContext dsl) {
        var provider = TestDatabaseConnectionProvider.fromControlledLaunch();
        if (!provider.isIsolatedLocalResource() || !"pgsuite".equals(provider.runId())
                || !provider.attemptId().matches("s[0-9]+")) {
            throw new IllegalStateException("An isolated PG18 suite database is required");
        }
        dsl.connection(connection -> {
            if (!connection.getCatalog().equals("mp_f8_pgsuite_" + provider.attemptId())
                    || !connection.getMetaData().getUserName().equals(provider.username())) {
                throw new IllegalStateException("Unexpected test database or role");
            }
            try (var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery(
                        "select count(*) from public.flyway_schema_history "
                                + "where success and ((version='1' and checksum=-1975529748) or version='2')")) {
                    if (!rows.next() || rows.getInt(1) != 2) {
                        throw new IllegalStateException("Missing canonical baseline or domain relocation");
                    }
                }
                statement.execute("""
                    TRUNCATE TABLE
                        timeline.apply_command,
                        timeline.timeline_revision_ref,
                        timeline.timeline_revision_parent,
                        timeline.project_revision_counter,
                        timeline.timeline_revision,
                        timeline.timeline_snapshot,
                        media.media_probe_observation,
                        media.media_stream,
                        artifacts.artifact_pin,
                        artifacts.artifact_replica,
                        artifacts.artifact,
                        render.client_export_session,
                        entitlement.quota_usage_operation,
                        entitlement.quota_usage,
                        render.render_job_status_history,
                        render.render_job,
                        render.product,
                        identity.project
                    RESTART IDENTITY CASCADE
                    """);
            }
        });
    }
}
