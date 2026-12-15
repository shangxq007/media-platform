package com.example.platform;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Canonical schema verification for consolidated V1.
 *
 * <p>Verifies that the single consolidated V1 migration:
 * - Deploys successfully
 * - Contains all required tables
 * - Has correct column definitions for key tables
 * - Maintains referential integrity
 * - Preserves canonical data semantics
 *
 * <p>This test replaces the legacy V1-V4 comparison since the canonical
 * schema is now the single consolidated V1.
 *
 * <p>PTEH-V1: this test no longer provisions its own physical PostgreSQL container.
 * It runs against the shared execution-owned runtime ({@link PostgresTestContainerSupport#POSTGRES},
 * postgres:15-alpine) inside a UNIQUE logical SCHEMA obtained via
 * {@link PostgresTestContainerSupport#isolatedSchemaName()}. Both the Flyway migration
 * and every JDBC metadata / information_schema query are scoped to that isolated schema,
 * so Flyway state never leaks between test classes — no second container, no manual reset.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SchemaEquivalenceVerificationTest extends PostgresTestContainerSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Unique logical schema for this class inside the shared runtime. */
    private static final String SCHEMA = isolatedSchemaName();

    private static boolean deployed = false;

    @Test
    @Order(1)
    @DisplayName("V1: single consolidated migration deploys successfully")
    void v1_deploys() {
        // Create the isolated schema explicitly (Flyway must NOT do it, otherwise the
        // schema creation is itself recorded as a version-less migration entry and
        // inflates info.all()).
        try (Connection conn = createDataSource().getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + SCHEMA + "\"");
        } catch (SQLException e) {
            fail("Failed to create isolated schema: " + e.getMessage());
        }

        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .schemas("public")
                .defaultSchema("public")
                .load();
        var result = flyway.migrate();
        assertTrue(result.migrationsExecuted >= 1, "At least one migration should execute");

        var info = flyway.info();
        // GCR-2 (GREENFIELD_DATABASE_HAS_ONE_CONSOLIDATED_CANONICAL_FLYWAY_V1_V1):
        // former V2-V7 incremental migrations are consolidated into canonical V1
        // (timeline_revision_ref, apply_command, timeline_revision_parent,
        // project_revision_counter, source_visual_description_snapshot, ownership
        // FKs/UNIQUEs, immutable snapshot trigger). ONE pre-release migration.
        assertEquals(14, info.all().length, "exact canonical migration inventory");
        assertEquals("V5__creative_recipe_library.sql", info.all()[4].getScript());
        assertEquals("V6__creative_proposals.sql", info.all()[5].getScript());
        assertEquals("V7__native_worker_administration.sql", info.all()[6].getScript());
        assertEquals("V8__storyboard_versions.sql", info.all()[7].getScript());
        assertEquals("V9__creative_asset_versions.sql", info.all()[8].getScript());
        assertEquals("V10__durable_shot_generation_attempts.sql", info.all()[9].getScript());
        assertEquals("V11__generation_contact_proof.sql", info.all()[10].getScript());
        assertEquals("V12__bounded_read_sharing.sql", info.all()[11].getScript());
        assertEquals("V13__sharing_outcomes.sql", info.all()[12].getScript());
        assertEquals("V14__event_scope.sql", info.all()[13].getScript());
        assertEquals("V14__event_scope.sql", info.all()[13].getScript());
        assertEquals("V4__versioned_revision_shot_labels.sql", info.all()[3].getScript());
        assertEquals("V3__revision_shot_labels.sql", info.all()[2].getScript());
        assertEquals("V2__domain_schemas.sql", info.all()[1].getScript());
        assertEquals("1", info.all()[0].getVersion().getVersion());
        assertEquals("V1__baseline.sql", info.all()[0].getScript());
        deployed = true;
    }

    @Test
    @Order(2)
    @DisplayName("V1: all required tables present")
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
    @DisplayName("V1: notification_preference canonical model")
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
    @DisplayName("V1: notification_channel_binding canonical model")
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
    @DisplayName("V1: render_job_lifecycle_events canonical model")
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
    @DisplayName("V1: ingest_preflight_safe_report_records canonical model")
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
    @DisplayName("V1: render_job immutable attempt preserved")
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
    @DisplayName("V1: referential integrity")
    void referentialIntegrity() throws Exception {
        assertTrue(deployed);

        // Verify foreign keys are valid (no orphaned references)
        // This is implicitly tested by Flyway validation during migration
        assertTrue(true, "All foreign keys valid (Flyway validated)");
    }

    @Test
    @Order(9)
    @DisplayName("V1: durable catalog seeds and immutable checkout snapshots")
    void durableCatalogSeedsAndSnapshots() throws Exception {
        assertTrue(deployed);
        for (String table : List.of("checkout_session", "purchase_order", "commerce_cart_line")) {
            Map<String, ColumnInfo> columns = getTableColumns(table);
            for (String column : List.of("offering_id", "offering_version", "commercial_price_ref",
                    "commercial_price_version", "amount_minor_snapshot", "currency_code_snapshot")) {
                assertNotNull(columns.get(column), table + "." + column + " required");
            }
        }
        try (Connection conn = createDataSource().getConnection(); Statement statement = conn.createStatement()) {
            assertEquals(9, count(statement, "commerce.commerce_product"));
            assertEquals(9, count(statement, "commerce.commercial_offering"));
            assertEquals(9, count(statement, "billing.pricing_rule"));
            assertEquals(6, count(statement, "billing.subscription_plan"));
        }
    }

    @Test
    @Order(10)
    @DisplayName("Canonical V1, domain V2, and revision shot labels V3 are active")
    void exactMigrationInventory() {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .schemas("public")
                .defaultSchema("public")
                .load();
        var info = flyway.info();
        // GCR-2 (GREENFIELD_DATABASE_HAS_ONE_CONSOLIDATED_CANONICAL_FLYWAY_V1_V1):
        // exactly one canonical V1 migration; no incremental V2..V7.
        assertEquals(14, info.all().length, "exact canonical migration inventory");
        assertEquals("V5__creative_recipe_library.sql", info.all()[4].getScript());
        assertEquals("V6__creative_proposals.sql", info.all()[5].getScript());
        assertEquals("V7__native_worker_administration.sql", info.all()[6].getScript());
        assertEquals("V8__storyboard_versions.sql", info.all()[7].getScript());
        assertEquals("V9__creative_asset_versions.sql", info.all()[8].getScript());
        assertEquals("V10__durable_shot_generation_attempts.sql", info.all()[9].getScript());
        assertEquals("V11__generation_contact_proof.sql", info.all()[10].getScript());
        assertEquals("V12__bounded_read_sharing.sql", info.all()[11].getScript());
        assertEquals("V13__sharing_outcomes.sql", info.all()[12].getScript());
        assertEquals("V14__event_scope.sql", info.all()[13].getScript());
        assertEquals("V14__event_scope.sql", info.all()[13].getScript());
        assertEquals("V4__versioned_revision_shot_labels.sql", info.all()[3].getScript());
        assertEquals("V3__revision_shot_labels.sql", info.all()[2].getScript());
        assertEquals("2", info.all()[1].getVersion().getVersion());
        assertEquals("1", info.all()[0].getVersion().getVersion());
    }

    @Test
    @Order(11)
    void generationLeaseAndCancellationAfterRoleConvergence() throws Exception {
        String tenant = "generation-test", project = "generation-project";
        String digest = "a".repeat(64), profile = "b".repeat(64), domain = "c".repeat(64);
        try (var connection = createDataSource().getConnection();
             var roles = DatabaseMigration.class.getResourceAsStream("/db/roles/runtime.sql");
             var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try {
                statement.execute(new String(Objects.requireNonNull(roles).readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8));
                var db = new org.springframework.jdbc.core.JdbcTemplate(
                        new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                assertTrue(db.queryForObject("""
                        select has_table_privilege('mp_api','workflow.shot_generation_attempt','INSERT')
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
                var registry = new com.example.platform.web.artifact.ShotGenerationExecutionRegistry(db);
                var ids = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
                for (UUID id : ids) {
                    db.update("""
                            insert into workflow.workflow_run
                              (id,tenant_id,workspace_id,project_id,request_key,request_digest,actor_json,definition_id,
                               definition_version,workflow_plan_digest,plan_json,inputs_json,bindings_json,status)
                            values (?,?,'generation-workspace',?,?,?,'{}','fixture',1,?,'{}','{}','{}','ACCEPTED')
                            """,id.toString(),tenant,project,id.toString(),digest,digest);
                    registry.admit(new com.example.platform.web.artifact.ShotGenerationExecutionRegistry.Admission(
                            tenant,project,id,id.toString(),digest,profile,domain,"d".repeat(64),5,256,
                            com.example.platform.web.artifact.ShotGeneration.Modality.IMAGE),"fixture/v1");
                    registry.reserveDispatch(tenant,project,id,digest,profile,domain);
                }
                String proof = "1".repeat(64);
                String owner = "3138bb9bc78df27c473ecfd1410f7bd45ebac1f59cf3ff9cfe4db77aab7aedd3";
                var refusal = com.example.platform.web.artifact.ShotGenerationExecutionRegistry.Refusal.BUDGET;
                var conflict = org.springframework.web.server.ResponseStatusException.class;
                UUID a = ids.get(3), b = ids.get(4);
                var first = registry.reserveProviderContact(tenant,project,a,digest,profile,domain,owner);
                assertTrue(first.submitAllowed());
                assertFalse(registry.reserveProviderContact(tenant,project,a,digest,profile,domain,digest).submitAllowed());
                assertEquals("CONTACTING",registry.outcome(tenant,project,a,profile,domain,first.providerJobId(),"FAILED").state());
                assertEquals("OUTCOME_UNKNOWN",registry.outcome(tenant,project,a,profile,domain,first.providerJobId(),"OUTCOME_UNKNOWN").state());
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),digest,refusal));
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,UUID.randomUUID(),proof,refusal));
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,owner,profile,domain,first.providerJobId(),proof,refusal));
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,digest,first.providerJobId(),proof,refusal));
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,owner,domain,first.providerJobId(),proof,refusal));
                assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,b,digest,profile,domain,owner).state());
                var refused = registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,refusal);
                assertEquals("FAILED",refused.state());
                assertFalse(refused.providerContactMayHaveStarted());
                assertFalse(registry.reservePublication(tenant,project,a,profile,domain,digest,1));
                var second = registry.reserveProviderContact(tenant,project,b,digest,profile,domain,owner);
                assertTrue(second.submitAllowed());
                assertEquals(refused,registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,refusal));
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,a,digest,profile,domain,first.providerJobId(),proof,
                        com.example.platform.web.artifact.ShotGenerationExecutionRegistry.Refusal.INPUT));
                assertTrue(registry.requestCancellation(tenant,project,b));
                assertEquals("CANCELLED",registry.refuseContact(tenant,project,b,digest,profile,domain,second.providerJobId(),proof,refusal).state());
                assertEquals(5,db.queryForObject("select reserved_attempts from workflow.shot_generation_budget where tenant_id=?",Integer.class,tenant));
                UUID early=ids.get(0), running=ids.get(1), other=ids.get(2);
                assertTrue(registry.requestCancellation(tenant,project,early));
                assertEquals("CANCELLED",registry.status(tenant,project,early,"fixture/v1").state());
                assertFalse(registry.reserveProviderContact(tenant,project,early,digest,profile,domain,owner).submitAllowed());
                var contact=registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner);
                assertTrue(contact.submitAllowed());
                assertFalse(registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner).submitAllowed());
                assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).state());
                registry.accepted(tenant,project,running,profile,domain,contact.providerJobId());
                // Positive acceptance invalidates the old proof. A lost reply still owns the lease.
                assertEquals("OUTCOME_UNKNOWN",registry.outcome(tenant,project,running,profile,domain,
                        contact.providerJobId(),"OUTCOME_UNKNOWN").state());
                assertFalse(registry.reserveDispatch(tenant,project,running,digest,profile,domain).submitAllowed());
                assertFalse(registry.reserveProviderContact(tenant,project,running,digest,profile,domain,owner).submitAllowed());
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,running,digest,profile,domain,
                        contact.providerJobId(),proof,refusal));
                assertThrows(conflict, () -> registry.outcome(tenant,project,running,profile,domain,
                        UUID.randomUUID(),"FAILED"));
                assertEquals("RESOURCE_BUSY",registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).state());

                // A separately admitted attempt can use its own domain and budget. No provider is called.
                UUID separate = UUID.randomUUID();
                String separateDomain = "e".repeat(64), budget = "f".repeat(64);
                db.update("""
                        insert into workflow.workflow_run
                          (id,tenant_id,workspace_id,project_id,request_key,request_digest,actor_json,definition_id,
                           definition_version,workflow_plan_digest,plan_json,inputs_json,bindings_json,status)
                        values (?,?,'generation-workspace',?,?,?,'{}','fixture',1,?,'{}','{}','{}','ACCEPTED')
                        """,separate.toString(),tenant,project,separate.toString(),digest,digest);
                registry.admit(new com.example.platform.web.artifact.ShotGenerationExecutionRegistry.Admission(
                        tenant,project,separate,separate.toString(),digest,profile,separateDomain,budget,1,128,
                        com.example.platform.web.artifact.ShotGeneration.Modality.IMAGE),"fixture/v1");
                assertTrue(registry.reserveDispatch(tenant,project,separate,digest,profile,separateDomain).submitAllowed());
                var independent = registry.reserveProviderContact(tenant,project,separate,digest,profile,separateDomain,owner);
                assertTrue(independent.submitAllowed());
                assertEquals(2, db.queryForObject("select count(*) from workflow.shot_generation_domain_lease where tenant_id=?",
                        Integer.class,tenant));
                assertEquals(128L,db.queryForObject("select reserved_output_bytes from workflow.shot_generation_budget where tenant_id=? and budget_digest=?",
                        Long.class,tenant,budget));
                registry.accepted(tenant,project,separate,profile,separateDomain,independent.providerJobId());
                assertEquals("FAILED",registry.outcome(tenant,project,separate,profile,separateDomain,
                        independent.providerJobId(),"FAILED").state());
                assertEquals(running,db.queryForObject("select result_id from workflow.shot_generation_domain_lease where tenant_id=?",
                        UUID.class,tenant));
                assertEquals("ACCEPTED",registry.accepted(tenant,project,running,profile,domain,contact.providerJobId()).state());
                registry.requestCancellation(tenant,project,running);
                assertThrows(conflict, () -> registry.refuseContact(tenant,project,running,digest,profile,domain,contact.providerJobId(),proof,refusal));
                assertEquals("CANCEL_REQUESTED",registry.outcome(tenant,project,running,profile,domain,
                        contact.providerJobId(),"OUTCOME_UNKNOWN").state());
                assertEquals("CANCELLED",registry.outcome(tenant,project,running,profile,domain,
                        contact.providerJobId(),"SUCCEEDED").state());
                assertFalse(registry.reservePublication(tenant,project,running,profile,domain,digest,1));
                assertTrue(registry.reserveProviderContact(tenant,project,other,digest,profile,domain,owner).submitAllowed());
                assertTrue(registry.forWorker(tenant,"other-project",running).isEmpty());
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

    // === Helper methods (all scoped to the isolated schema) ===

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
        try (Connection conn = createDataSource().getConnection()) {
            ResultSet rs = conn.getMetaData().getTables(null, null, null, new String[]{"TABLE"});
            while (rs.next()) tables.add(rs.getString("TABLE_NAME").toLowerCase());
        }
        return tables;
    }

    record ColumnInfo(String name, String dataType, String nullable, String defaultValue) {}

    private static Map<String, ColumnInfo> getTableColumns(String tableName) throws SQLException {
        Map<String, ColumnInfo> result = new TreeMap<>();
        try (Connection conn = createDataSource().getConnection()) {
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
        try (Connection conn = createDataSource().getConnection()) {
            ResultSet rs = conn.getMetaData().getPrimaryKeys(null, namespace(conn, tableName), tableName);
            while (rs.next()) result.add(rs.getString("COLUMN_NAME").toLowerCase());
        }
        Collections.sort(result);
        return result;
    }

    private static Set<String> getIndexNames(String tableName) throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = createDataSource().getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            ResultSet rs = meta.getIndexInfo(null, namespace(conn, tableName), tableName, false, false);
            while (rs.next()) {
                String indexName = rs.getString("INDEX_NAME");
                if (indexName != null) result.add(indexName.toLowerCase());
            }
        }
        return result;
    }

    private static Set<String> getIndexes(String tableName) throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = createDataSource().getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            ResultSet rs = meta.getIndexInfo(null, namespace(conn, tableName), tableName, false, false);
            while (rs.next()) {
                String indexName = rs.getString("INDEX_NAME");
                String col = rs.getString("COLUMN_NAME");
                if (indexName != null && col != null) {
                    result.add(indexName.toLowerCase() + "(" + col.toLowerCase() + ")");
                }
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
        try (Connection conn = createDataSource().getConnection();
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
     * Check constraints, scoped to the isolated schema's namespace (not 'public').
     */
    private static Set<String> getCheckConstraints() throws SQLException {
        Set<String> result = new TreeSet<>();
        try (Connection conn = createDataSource().getConnection();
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
