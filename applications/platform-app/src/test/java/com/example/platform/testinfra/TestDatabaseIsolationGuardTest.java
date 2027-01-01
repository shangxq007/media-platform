package com.example.platform.testinfra;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PTEH-V1: guards proving the execution-owned runtime starts clean (no cross-build
 * Flyway leakage) and that empty-database semantics are achievable WITHOUT a new
 * physical container — via a unique logical schema inside the shared runtime.
 *
 * <p>Extends PostgresTestContainerSupport (isolated PostgreSQL 18).
 */
class TestDatabaseIsolationGuardTest extends PostgresTestContainerSupport {

    /** Isolated schema used by this test; dropped in @AfterAll. */
    private static String isolatedSchema;
    private static Connection sharedConnection;

    /**
     * Ensure the shared runtime's default (public) schema is migrated before the guard
     * assertions run. The guard asserts the resulting history matches the exact build inventory; migrating
     * here is idempotent (Flyway is a no-op if V1 is already applied) and does not mask
     * leakage — any extra applied version (e.g. a leaked V7) would still be present in
     * flyway_schema_history and fail the assertion.
     */
    @BeforeAll
    static void migrateSharedRuntime() {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load();
        flyway.migrate();
    }

    /** Obtain (once) a raw connection to the shared runtime. */
    private static Connection connection() throws SQLException {
        if (sharedConnection == null || sharedConnection.isClosed()) {
            sharedConnection = createDataSource().getConnection();
        }
        return sharedConnection;
    }

    private record Inventory(List<String> versions, List<String> scripts) {}

    private Inventory applied() throws SQLException {
        // The shared runtime's default (public) schema is migrated by the Spring context
        // tests. Assert that Flyway history contains exactly this candidate's migrations,
        // including the durable shot-generation attempt schema, with no leaked build state.
        List<String> versions = new ArrayList<>();
        List<String> scripts = new ArrayList<>();
        try (Statement stmt = connection().createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT version, script FROM flyway_schema_history ORDER BY installed_rank")) {
            while (rs.next()) {
                versions.add(rs.getString("version"));
                scripts.add(rs.getString("script"));
            }
        }

        return new Inventory(versions, scripts);
    }

    @Test
    @DisplayName("The original V1 baseline is unique and retains its approved schema migration prefix")
    void sharedRuntimeHistoryIsExactlyThisBuildsV1() throws Exception {
        var inventory = applied();
        var versions = inventory.versions();
        var scripts = inventory.scripts();
        assertEquals(14, versions.size(), "only this build's migrations are allowed");
        assertEquals("1", versions.getFirst());
        assertEquals("V1__baseline.sql", scripts.getFirst());
        assertEquals(List.of("V1__baseline.sql", "V2__domain_schemas.sql"), scripts.subList(0, 2));
        assertFalse(scripts.contains("V7__user_workflow_definition_v1.sql"));
        assertEquals(1, java.util.Collections.frequency(versions, "1"));
        assertEquals(1, java.util.Collections.frequency(scripts, "V1__baseline.sql"));
    }

    @Test
    @DisplayName("shared runtime Flyway history matches the exact approved migration inventory")
    void sharedRuntimeHistoryMatchesExactApprovedInventory() throws Exception {
        var inventory = applied();
        var versions = inventory.versions();
        var scripts = inventory.scripts();
        assertEquals(java.util.List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14"), versions,
                "Unexpected applied migration inventory in the shared runtime, got: " + versions);
        assertEquals("1", versions.get(0), "first applied migration must be version 1");
        assertEquals("V1__baseline.sql", scripts.get(0),
                "first applied migration script must be V1__baseline.sql");
        assertEquals(java.util.List.of("V1__baseline.sql", "V2__domain_schemas.sql", "V3__revision_shot_labels.sql",
                "V4__versioned_revision_shot_labels.sql", "V5__creative_recipe_library.sql", "V6__creative_proposals.sql",
                "V7__native_worker_administration.sql", "V8__storyboard_versions.sql", "V9__creative_asset_versions.sql",
                "V10__durable_shot_generation_attempts.sql", "V11__generation_contact_proof.sql", "V12__bounded_read_sharing.sql", "V13__sharing_outcomes.sql", "V14__event_scope.sql"), scripts,
                "Only the approved migrations may be present in the shared runtime: " + scripts);
        assertFalse(scripts.contains("V7__user_workflow_definition_v1.sql"),
                "No leaked V7 migration must be present");
    }

    @Test
    @DisplayName("isolated schema starts empty — no user tables before migration")
    void isolatedSchemaIsEmptyBeforeMigration() throws Exception {
        // Proves empty-database semantics WITHOUT a new physical container: a fresh
        // logical schema inside the shared runtime contains zero user tables before any
        // migration runs in it.
        isolatedSchema = isolatedSchemaName();
        try (Statement stmt = connection().createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + isolatedSchema + "\"");
        }

        int tableCount;
        try (Statement stmt = connection().createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT count(*) FROM pg_tables WHERE schemaname = '" + isolatedSchema + "'")) {
            assertTrue(rs.next());
            tableCount = rs.getInt(1);
        }

        assertEquals(0, tableCount,
                "Freshly created isolated schema must contain zero user tables before migration");
    }

    @AfterAll
    static void dropIsolatedSchema() {
        // Keep repeated runs tidy: drop the isolated schema via the shared runtime.
        if (isolatedSchema != null) {
            try (Statement stmt = connection().createStatement()) {
                stmt.execute("DROP SCHEMA IF EXISTS \"" + isolatedSchema + "\" CASCADE");
            } catch (SQLException e) {
                System.err.println("Warning: failed to drop isolated schema: " + e.getMessage());
            }
        }
        if (sharedConnection != null) {
            try {
                sharedConnection.close();
            } catch (SQLException e) {
                // ignore on close
            }
        }
    }
}
