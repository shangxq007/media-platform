package com.example.platform;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;

import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Flyway starts in public on the selector's disposable PG18 database. V2 moves the domain tables. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SchemaEquivalenceVerificationTest extends PostgresTestContainerSupport {

    private static boolean deployed;

    private static Flyway migrations() {
        return Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .schemas("public")
                .defaultSchema("public")
                .load();
    }

    @Test
    @Order(1)
    @DisplayName("Deploy the canonical migrations on a fresh database")
    void v1_deploys() {
        Flyway flyway = migrations();
        assertEquals(0, flyway.info().applied().length, "database already migrated");
        var result = flyway.migrate();
        assertEquals(CanonicalMigrationInventory.SCRIPTS.size(), result.migrationsExecuted);
        flyway.validate();
        CanonicalMigrationInventory.assertApplied(flyway.info().applied());
        deployed = true;
    }

    @Test
    @Order(2)
    @DisplayName("Migrated schema: all required tables present")
    void allRequiredTablesPresent() throws Exception {
        assertTrue(deployed);

        Set<String> tables = getTables();
        tables.remove("flyway_schema_history");

        // Canonical tables that must exist
        assertTrue(tables.contains("notification_preference"), "notification_preference required");
        assertTrue(tables.contains("timeline_revision_ref"), "timeline_revision_ref required (OPTM V2)");
        assertTrue(tables.contains("apply_command"), "apply_command required (OPTM V2)");
        assertTrue(tables.contains("notification_channel_binding"), "notification_channel_binding required");
        assertTrue(tables.contains("notification_delivery"), "notification_delivery required");
        assertTrue(tables.contains("notification_template"), "notification_template required");
        assertTrue(tables.contains("notification_event"), "notification_event required");
        assertTrue(tables.contains("notification_record"), "notification_record required");
        assertTrue(tables.contains("notification_subscription"), "notification_subscription required");
        assertTrue(tables.contains("notification_event_definition"), "notification_event_definition required");
        assertTrue(tables.contains("notification_delivery_record"), "notification_delivery_record required");
        assertTrue(tables.contains("notification_user_inbox"), "notification_user_inbox required");
        assertTrue(tables.contains("render_job"), "render_job required");
        assertTrue(tables.contains("render_job_status_history"), "render_job_status_history required");
        assertTrue(tables.contains("render_job_lifecycle_events"), "render_job_lifecycle_events required");
        for (String retired : List.of("render_job_lease","render_job_queue","render_worker",
                "delivery_job","delivery_policy","delivery_destination"))
            assertFalse(tables.contains(retired), "R1E retired table must be absent: " + retired);
        for (String authority : List.of("render_binding_inputs","render_graph_execution","delivery","wf_artifact_reuse_index"))
            assertTrue(tables.contains(authority), "Formal execution/reuse/delivery authority required: " + authority);
        assertTrue(tables.contains("wf_request_work_resolution"),
                "worker-fabric RequestWork resolution authority required");
        assertTrue(tables.contains("wf_host_resource_snapshot"),
                "worker-fabric host snapshot authority required");
        assertTrue(tables.contains("wf_host_resource_snapshot_device"),
                "worker-fabric immutable host snapshot device membership required");
        assertTrue(tables.contains("wf_host_snapshot_generation_authority"),
                "worker-fabric durable host snapshot generation authority required");
        assertTrue(tables.contains("wf_host_registration"),
                "worker-fabric host registration authority required");
        assertTrue(tables.contains("wf_runtime_registration"),
                "worker-fabric runtime registration authority required");
        assertTrue(tables.contains("wf_execution_backend_selection"),
                "worker-fabric placement authority required");
        assertTrue(tables.contains("wf_execution_assignment"),
                "worker-fabric execution assignment authority required");
        assertTrue(tables.contains("wf_reservation"),
                "worker-fabric reservation authority required");
        assertTrue(tables.contains("wf_task_lease"),
                "worker-fabric task lease authority required");
        assertTrue(tables.contains("wf_execution_observation"),
                "worker-fabric normalized observation evidence required");
        assertTrue(tables.contains("wf_completion_event"),
                "worker-fabric fenced completion authority required");
        Map<String, ColumnInfo> completionColumns = getTableColumns("wf_completion_event");
        assertTrue(completionColumns.containsKey("artifact_id"),
                "Completion must link canonical Artifact identity");
        assertFalse(completionColumns.containsKey("artifact_commit_reference"),
                "Completion must not retain the opaque Artifact commit reference");
        assertFalse(completionColumns.containsKey("artifact_committed_at"),
                "Completion must not retain non-authoritative Artifact commit time");
        assertEquals("NO", completionColumns.get("artifact_id").nullable());
        assertTrue(getIndexNames("wf_completion_event")
                        .contains("ix_wf_completion_event_artifact_id"),
                "Completion Artifact FK requires its query/index support");
        assertTrue(tables.contains("observed_runtime_usage"),
                "observed_runtime_usage authority required");
        assertTrue(tables.contains("billable_usage"), "billable_usage authority required");
        assertTrue(tables.contains("payment_transaction"), "payment_transaction authority required");
        assertTrue(tables.contains("payment_command"), "payment_command authority required");
        assertTrue(tables.contains("provider_webhook_receipt"), "provider_webhook_receipt required");
        assertTrue(tables.contains("payment_refund"), "payment_refund authority required");
        assertTrue(tables.contains("payment_outbox"), "payment_outbox authority required");
        assertTrue(tables.contains("commerce_product"), "commerce_product authority required");
        assertTrue(tables.contains("commercial_offering"), "commercial_offering authority required");
        assertTrue(tables.contains("product_catalog_command"), "product_catalog_command audit required");
        assertFalse(tables.contains("commerce_price"), "Commerce must not own a second price authority");
        assertFalse(tables.contains("payment_attempt"), "legacy payment_attempt must be absent");
        assertFalse(tables.contains("provider_webhook_event"),
                "raw provider_webhook_event must be absent");
        assertFalse(tables.contains("usage_record"), "legacy usage_record must be absent");
        assertFalse(tables.contains("render_usage_record"),
                "render_usage_record shadow must be absent");
        assertFalse(tables.contains("render_billing_record"), "Render billing shadow must be absent");
        // P1: ownerless Product-layer tables retired (render_history, render_preset, asset_library,
        // timeline_template, ai_suggestion removed from V1 — no canonical owner existed)
        assertTrue(tables.contains("ingest_preflight_safe_report_records"), "ingest_preflight_safe_report_records required");
        assertTrue(tables.contains("outbox_events"), "outbox_events required");
        assertTrue(tables.contains("audit_records"), "audit_records required");
        assertTrue(tables.contains("tenant"), "tenant required");
        assertTrue(tables.contains("project"), "project required");
        assertTrue(tables.contains("workspace"), "workspace required");
        assertTrue(tables.contains("user"), "user required");
    }

    @Test
    @Order(3)
    @DisplayName("Migrated schema: notification_preference canonical model")
    void notification_preference_model() throws Exception {
        assertTrue(deployed);

        Map<String, ColumnInfo> columns = getTableColumns("notification_preference");

        // Canonical per-user global preference model
        assertNotNull(columns.get("id"), "id required");
        assertNotNull(columns.get("tenant_id"), "tenant_id required");
        assertNotNull(columns.get("user_id"), "user_id required");
        assertNotNull(columns.get("global_enabled"), "global_enabled required");
        assertNotNull(columns.get("channel_enabled"), "channel_enabled required");
        assertNotNull(columns.get("event_enabled"), "event_enabled required");
        assertNotNull(columns.get("quiet_hours_start"), "quiet_hours_start required");
        assertNotNull(columns.get("quiet_hours_end"), "quiet_hours_end required");
        assertNotNull(columns.get("quiet_hours_timezone"), "quiet_hours_timezone required");
        assertNotNull(columns.get("digest_mode"), "digest_mode required");
        assertNotNull(columns.get("critical_override"), "critical_override required");
        assertNotNull(columns.get("created_at"), "created_at required");
        assertNotNull(columns.get("updated_at"), "updated_at required");

        // Verify types
        assertEquals("bool", columns.get("global_enabled").dataType, "global_enabled type");
        assertEquals("text", columns.get("channel_enabled").dataType, "channel_enabled type");
        assertEquals("text", columns.get("event_enabled").dataType, "event_enabled type");
        assertEquals("varchar", columns.get("digest_mode").dataType, "digest_mode type");

        // Verify unique constraint on (tenant_id, user_id)
        Set<String> uniqueConstraints = getUniqueConstraints();
        assertTrue(uniqueConstraints.contains("notification_preference.tenant_id,user_id"),
                "notification_preference unique on (tenant_id, user_id)");

        // Verify digest_mode check constraint
        Set<String> checkConstraints = getCheckConstraints();
        boolean hasDigestCheck = checkConstraints.stream()
                .filter(s -> s.startsWith("notification_preference|"))
                .anyMatch(s -> s.contains("digest_mode") && s.contains("IMMEDIATE"));
        assertTrue(hasDigestCheck, "digest_mode check constraint required");
    }

    @Test
    @Order(4)
    @DisplayName("Migrated schema: notification_channel_binding canonical model")
    void notification_channel_binding_model() throws Exception {
        assertTrue(deployed);

        Map<String, ColumnInfo> columns = getTableColumns("notification_channel_binding");

        assertNotNull(columns.get("id"), "id required");
        assertNotNull(columns.get("tenant_id"), "tenant_id required");
        assertNotNull(columns.get("user_id"), "user_id required");
        assertNotNull(columns.get("channel_type"), "channel_type required");
        assertNotNull(columns.get("provider"), "provider required");
        assertNotNull(columns.get("verification_status"), "verification_status required");
        assertNotNull(columns.get("disabled_reason"), "disabled_reason required");
        assertNotNull(columns.get("last_verified_at"), "last_verified_at required");
        assertNotNull(columns.get("destination_masked"), "destination_masked required");
        assertNotNull(columns.get("destination_encrypted"), "destination_encrypted required");
        assertNotNull(columns.get("enabled"), "enabled required");
        assertNotNull(columns.get("failure_count"), "failure_count required");
    }

    @Test
    @Order(5)
    @DisplayName("Migrated schema: render_job_lifecycle_events canonical model")
    void render_job_lifecycle_events_model() throws Exception {
        assertTrue(deployed);

        Map<String, ColumnInfo> columns = getTableColumns("render_job_lifecycle_events");

        assertNotNull(columns.get("id"), "id required");
        assertNotNull(columns.get("tenant_id"), "tenant_id required");
        assertNotNull(columns.get("project_id"), "project_id required");
        assertNotNull(columns.get("render_job_id"), "render_job_id required");
        assertNotNull(columns.get("event_type"), "event_type required");
        assertNotNull(columns.get("status_from"), "status_from required");
        assertNotNull(columns.get("status_to"), "status_to required");
        assertNotNull(columns.get("worker_id"), "worker_id required");
        assertNotNull(columns.get("attempt"), "attempt required");
        assertNotNull(columns.get("retry_count"), "retry_count required");
        assertNotNull(columns.get("recovery_count"), "recovery_count required");
        assertNotNull(columns.get("event_time"), "event_time required");
        assertNotNull(columns.get("payload_json"), "payload_json required");
        assertNotNull(columns.get("source"), "source required");

        // Verify indexes - check by index name prefix
        Set<String> indexNames = getIndexNames("render_job_lifecycle_events");
        assertTrue(indexNames.contains("idx_lifecycle_events_job"),
                "idx_lifecycle_events_job required, got: " + indexNames);
        assertTrue(indexNames.contains("idx_lifecycle_events_project"),
                "idx_lifecycle_events_project required");
        assertTrue(indexNames.contains("idx_lifecycle_events_tenant"),
                "idx_lifecycle_events_tenant required");
    }

    @Test
    @Order(6)
    @DisplayName("Migrated schema: ingest_preflight_safe_report_records canonical model")
    void ingest_preflight_safe_report_records_model() throws Exception {
        assertTrue(deployed);

        Map<String, ColumnInfo> columns = getTableColumns("ingest_preflight_safe_report_records");

        assertNotNull(columns.get("id"), "id required");
        assertNotNull(columns.get("tenant_id"), "tenant_id required");
        assertNotNull(columns.get("project_id"), "project_id required");
        assertNotNull(columns.get("raw_media_product_id"), "raw_media_product_id required");
        assertNotNull(columns.get("upload_attempt_id"), "upload_attempt_id required");
        assertNotNull(columns.get("created_at"), "created_at required");
        assertNotNull(columns.get("expires_at"), "expires_at required");
        assertNotNull(columns.get("lifecycle_state"), "lifecycle_state required");
        assertNotNull(columns.get("persistence_mode"), "persistence_mode required");
        assertNotNull(columns.get("access_scope"), "access_scope required");
        assertNotNull(columns.get("retention_days"), "retention_days required");
        assertNotNull(columns.get("overall_decision"), "overall_decision required");
        assertNotNull(columns.get("policy_decision"), "policy_decision required");

        // Verify check constraints
        Set<String> checkConstraints = getCheckConstraints();
        boolean hasRetentionCheck = checkConstraints.stream()
                .filter(s -> s.startsWith("ingest_preflight_safe_report_records|"))
                .anyMatch(s -> s.contains("retention_days"));
        assertTrue(hasRetentionCheck, "retention_days check constraint required");

        boolean hasAccessScopeCheck = checkConstraints.stream()
                .filter(s -> s.startsWith("ingest_preflight_safe_report_records|"))
                .anyMatch(s -> s.contains("DEV_ONLY"));
        assertTrue(hasAccessScopeCheck, "access_scope DEV_ONLY check required");
    }

    @Test
    @Order(7)
    @DisplayName("Migrated schema: render_job immutable attempt preserved")
    void render_job_immutable() throws Exception {
        assertTrue(deployed);

        Map<String, ColumnInfo> columns = getTableColumns("render_job");

        assertNotNull(columns.get("id"), "id required");
        assertNotNull(columns.get("project_id"), "project_id required");
        assertNotNull(columns.get("status"), "status required");
        assertNotNull(columns.get("created_at"), "created_at required");
        for (String retired : List.of("selected_provider","ai_script","artifact_uri","pipeline_plan_json",
                "pipeline_execution_json","base_job_id","trace_id"))
            assertNull(columns.get(retired), "R1E retired Render field must be absent: " + retired);
        assertNotNull(columns.get("timeline_revision_id"), "frozen revision pin required");
        assertNotNull(columns.get("incremental_reference_job_id"), "formal incremental reference required");
        assertNotNull(columns.get("graph_preparation_deadline"), "bounded graph preparation required");
        assertEquals("NO", columns.get("initiator_type").nullable(), "initiator_type immutable/non-null");
        assertEquals("NO", columns.get("initiator_id").nullable(), "initiator_id immutable/non-null");
        assertEquals("NO", columns.get("initiator_tenant_id").nullable(), "initiator tenant immutable/non-null");

        // Verify primary key
        List<String> pk = getPrimaryKeys("render_job");
        assertEquals(List.of("id"), pk, "render_job PK");
    }

    @Test
    @Order(8)
    @DisplayName("Migrated schema: referential integrity")
    void referentialIntegrity() throws Exception {
        assertTrue(deployed);

        String sql = """
                select n.nspname || '.' || child.relname || '.' || c.conname,
                       string_agg(a.attname, ',' order by k.pos),
                       pn.nspname || '.' || parent.relname,
                       string_agg(b.attname, ',' order by k.pos),
                       c.confdeltype, c.convalidated,
                       exists (select from pg_trigger t where t.tgconstraint = c.oid
                               and t.tgenabled not in ('O', 'A'))
                from pg_constraint c
                join pg_class child on child.oid = c.conrelid
                join pg_namespace n on n.oid = child.relnamespace
                join pg_class parent on parent.oid = c.confrelid
                join pg_namespace pn on pn.oid = parent.relnamespace
                cross join lateral unnest(c.conkey, c.confkey) with ordinality k(src, dst, pos)
                join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k.src
                join pg_attribute b on b.attrelid = c.confrelid and b.attnum = k.dst
                where c.contype = 'f' and n.nspname not in ('pg_catalog', 'information_schema')
                group by c.oid, n.nspname, child.relname, pn.nspname, parent.relname
                """;
        record ForeignKey(String columns, String parent, String referencedColumns, String onDelete) {}
        var keys = new HashMap<String, ForeignKey>();
        try (var connection = openConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                String name = rows.getString(1);
                assertTrue(rows.getBoolean(6), "Unvalidated foreign key " + name);
                assertFalse(rows.getBoolean(7), "Inactive foreign key trigger " + name);
                keys.put(name, new ForeignKey(rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getString(5)));
            }
        }
        // pg_constraint.confdeltype 'r' means RESTRICT.
        assertEquals(new ForeignKey("tenant_id", "identity.tenant", "id", "r"),
                keys.get("identity.project.fk_project_tenant"));
        assertEquals(new ForeignKey("project_id", "identity.project", "id", "r"),
                keys.get("render.render_job.fk_render_job_project"));
        assertEquals(new ForeignKey("tenant_id,project_id", "identity.project", "tenant_id,id", "r"),
                keys.get("timeline.timeline_revision.fk_timeline_revision_project"));
        assertEquals(new ForeignKey("object_id,replica_id", "storage.storage_object_placement",
                        "object_id,replica_id", "r"),
                keys.get("storage.storage_placement_receipt.fk_storage_placement_receipt_placement"));
    }

    @Test
    @Order(9)
    @DisplayName("Migrated schema: durable catalog seeds and immutable checkout snapshots")
    void durableCatalogSeedsAndSnapshots() throws Exception {
        assertTrue(deployed);
        for (String table : List.of("checkout_session", "purchase_order", "commerce_cart_line")) {
            Map<String, ColumnInfo> columns = getTableColumns(table);
            for (String column : List.of("offering_id", "offering_version", "commercial_price_ref",
                    "commercial_price_version", "amount_minor_snapshot", "currency_code_snapshot")) {
                assertNotNull(columns.get(column), table + "." + column + " required");
            }
        }
        try (Connection conn = openConnection(); Statement statement = conn.createStatement()) {
            assertEquals(9, count(statement, "commerce.commerce_product"));
            assertEquals(9, count(statement, "commerce.commercial_offering"));
            assertEquals(9, count(statement, "billing.pricing_rule"));
            assertEquals(6, count(statement, "billing.subscription_plan"));
        }
    }

    @Test
    @Order(10)
    @DisplayName("Every migration on the classpath is applied in order")
    void exactMigrationInventory() {
        CanonicalMigrationInventory.assertApplied(migrations().info().all());
    }

    @Test
    @Order(11)
    void generationLeaseAndCancellationAfterRoleConvergence() throws Exception {
        String tenant = "generation-test", project = "generation-project";
        String digest = "a".repeat(64), profile = "b".repeat(64), domain = "c".repeat(64);
        try (var connection = openConnection();
             var roles = DatabaseMigration.class.getResourceAsStream("/db/roles/runtime.sql");
             var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try {
                statement.execute(new String(Objects.requireNonNull(roles).readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8));
                var db = new org.springframework.jdbc.core.JdbcTemplate(
                        new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                assertTrue(db.queryForObject("""
                        select has_table_privilege('mp_api','analytics.nlq_report_definition','UPDATE')
                           and has_table_privilege('mp_api','analytics.nlq_query_history','INSERT')
                           and has_table_privilege('mp_api','analytics.nlq_report_execution','INSERT')
                           and not exists (
                               select 1 from (values ('analytics.user_behavior_event'), ('analytics.user_profile'),
                                   ('analytics.user_habits'), ('analytics.user_segment')) as retired(name)
                                where has_table_privilege('mp_api', retired.name, 'INSERT,UPDATE,DELETE,TRUNCATE')
                                   or has_table_privilege('mp_worker', retired.name, 'INSERT,UPDATE,DELETE,TRUNCATE')
                                   or not has_table_privilege('mp_readonly', retired.name, 'SELECT'))
                           and has_table_privilege('mp_api','workflow.shot_generation_attempt','INSERT')
                           and has_table_privilege('mp_api','workflow.shot_generation_budget','UPDATE')
                           and has_column_privilege('mp_api','workflow.shot_generation_domain_lease','acquired_at','UPDATE')
                           and not has_table_privilege('mp_worker','workflow.shot_generation_attempt','UPDATE')
                           and has_table_privilege('mp_api','entitlement.share_operation_result','SELECT')
                           and has_table_privilege('mp_api','entitlement.share_operation_result','INSERT')
                           and has_table_privilege('mp_api','entitlement.share_operation_result','DELETE')
                           and not has_table_privilege('mp_api','entitlement.share_operation_result','UPDATE')
                           and not has_table_privilege('mp_worker','entitlement.share_operation_result','SELECT')
                           and not has_table_privilege('mp_readonly','entitlement.share_operation_result','SELECT')
                        """, Boolean.class));
                db.update("insert into identity.tenant(id,name,created_at) values (?, 'Fixture',now())",tenant);
                db.update("insert into identity.workspace(id,tenant_id,name,created_at,updated_at) values ('generation-workspace',?,'Fixture',now(),now())",tenant);
                db.update("insert into identity.project(id,tenant_id,workspace_id,name,created_at) values (?,?,'generation-workspace','Fixture',now())",project,tenant);
                com.example.platform.migration.GenerationLeaseAssertions.verify(db, tenant, project, digest, profile, domain);
            } finally {
                connection.rollback();
            }
        }
    }

    private static int count(Statement statement, String table) throws SQLException {
        try (ResultSet result = statement.executeQuery("SELECT count(*) FROM " + table)) {
            result.next();
            return result.getInt(1);
        }
    }

    private static String namespace(Connection conn, String table) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(
                "select schemaname from pg_catalog.pg_tables where tablename=? and schemaname not like 'pg_%'")) {
            stmt.setString(1, table);
            try (ResultSet rows = stmt.executeQuery()) {
                assertTrue(rows.next(), "Missing table " + table);
                String owner = rows.getString(1);
                assertFalse(rows.next(), "Multiple application schemas own " + table);
                return owner;
            }
        }
    }

    private static Set<String> getTables() throws SQLException {
        Set<String> tables = new TreeSet<>();
        try (Connection conn = openConnection()) {
            ResultSet rs = conn.getMetaData().getTables(null, null, null, new String[]{"TABLE"});
            while (rs.next()) tables.add(rs.getString("TABLE_NAME").toLowerCase());
        }
        return tables;
    }

    record ColumnInfo(String name, String dataType, String nullable, String defaultValue) {}

    private static Map<String, ColumnInfo> getTableColumns(String tableName) throws SQLException {
        Map<String, ColumnInfo> result = new TreeMap<>();
        try (Connection conn = openConnection()) {
            ResultSet rs = conn.getMetaData().getColumns(null, namespace(conn, tableName), tableName, null);
            while (rs.next()) {
                String col = rs.getString("COLUMN_NAME").toLowerCase();
                String type = rs.getString("TYPE_NAME").toLowerCase();
                String nullable = rs.getString("IS_NULLABLE");
                String def = rs.getString("COLUMN_DEF");
                result.put(col, new ColumnInfo(col, type, nullable, def));
            }
        }
        return result;
    }

    private static List<String> getPrimaryKeys(String tableName) throws SQLException {
        List<String> result = new ArrayList<>();
        try (Connection conn = openConnection()) {
            ResultSet rs = conn.getMetaData().getPrimaryKeys(null, namespace(conn, tableName), tableName);
            while (rs.next()) result.add(rs.getString("COLUMN_NAME").toLowerCase());
        }
        Collections.sort(result);
        return result;
    }

    private static Set<String> getIndexNames(String tableName) throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = openConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            ResultSet rs = meta.getIndexInfo(null, namespace(conn, tableName), tableName, false, false);
            while (rs.next()) {
                String indexName = rs.getString("INDEX_NAME");
                if (indexName != null) result.add(indexName.toLowerCase());
            }
        }
        return result;
    }

    /**
     * Unique constraints, CORRELATED by table_schema (the historical bug: joining
     * key_column_usage only on constraint_name crosses schemas and produces spurious
     * matches when two schemas share a constraint name).
     */
    private static Set<String> getUniqueConstraints() throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = openConnection();
             PreparedStatement ps = conn.prepareStatement(
                "SELECT tc.table_name, string_agg(kcu.column_name, ',' ORDER BY kcu.ordinal_position) " +
                "FROM information_schema.table_constraints tc " +
                "JOIN information_schema.key_column_usage kcu " +
                "  ON tc.constraint_name=kcu.constraint_name AND tc.table_schema=kcu.table_schema " +
                "WHERE tc.constraint_type='UNIQUE' AND tc.table_schema NOT IN ('public','information_schema','pg_catalog') " +
                "GROUP BY tc.table_name, tc.constraint_name ORDER BY tc.table_name")) {
            ResultSet rs = ps.executeQuery();
            while (rs.next()) result.add(rs.getString(1) + "." + rs.getString(2));
        }
        return result;
    }

    /**
     * Check constraints, scoped to the application schemas.
     */
    private static Set<String> getCheckConstraints() throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = openConnection();
             PreparedStatement ps = conn.prepareStatement(
                "SELECT c.relname, pg_get_constraintdef(pc.oid) FROM pg_constraint pc " +
                "JOIN pg_class c ON pc.conrelid = c.oid " +
                "WHERE pc.contype='c' AND pc.connamespace NOT IN ('pg_catalog'::regnamespace,'public'::regnamespace) ORDER BY 1, 2")) {
            ResultSet rs = ps.executeQuery();
            while (rs.next()) result.add(rs.getString(1) + "|" + rs.getString(2));
        }
        return result;
    }
}
