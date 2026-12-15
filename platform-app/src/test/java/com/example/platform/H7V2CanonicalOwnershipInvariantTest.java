package com.example.platform;

import com.example.platform.migration.CanonicalRevisionTransactions;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.platform.timeline.app.ProjectRevisionNumberAllocator;
import java.sql.Connection;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.example.platform.shared.test.PostgresTestContainerSupport;

/** The registered PG18 selector and the inherited transaction matrix share this migrated database. */
class H7V2CanonicalOwnershipInvariantTest extends CanonicalRevisionTransactions {
    private static Flyway flyway;

    private static final class MatrixDatabase extends PostgresTestContainerSupport {
        static void migrate() {
            String schema = isolatedSchemaName();
            String scopedUrl = scopedJdbcUrl(schema);
            flyway = Flyway.configure()
                    .dataSource(scopedUrl, username(), password())
                    .schemas("public")
                    .defaultSchema("public")
                    .createSchemas(true)
                    .locations("classpath:db/migration")
                    .load();
            flyway.migrate();
            var ds = new DriverManagerDataSource();
            ds.setDriverClassName(driverClassName());
            ds.setUrl(scopedUrl);
            ds.setUsername(username());
            ds.setPassword(password());
            ds.setConnectionProperties(connectionProperties());
            connect(ds, schema);
        }
    }

    @BeforeAll
    static void migrateExactCanonicalV1() {
        MatrixDatabase.migrate();
    }

    @Test
    @DisplayName("CONCURRENT_REVISION_ALLOCATION=PASS (independent connections, one project counter row)")
    protected void concurrentAllocatorUsesIndependentConnectionsAndAllocatesDistinctProjectNumbers()
            throws Exception {
        String project = createOwnedProject("p-concurrent-allocator");
        ProjectRevisionNumberAllocator allocator = new ProjectRevisionNumberAllocator();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Long> allocation = () -> {
                try (Connection connection = dataSource.getConnection()) {
                    connection.setAutoCommit(false);
                    DSLContext threadDsl = DSL.using(connection, org.jooq.SQLDialect.POSTGRES);
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    long number = allocator.allocate(threadDsl, project);
                    connection.commit();
                    return number;
                }
            };
            var first = executor.submit(allocation);
            var second = executor.submit(allocation);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertEquals(Set.of(1L, 2L), Set.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)));
        }
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from timeline.project_revision_counter where project_id = ?",
                Integer.class, project));
        assertEquals(2L, jdbc.queryForObject(
                "select next_revision_number from timeline.project_revision_counter where project_id = ?",
                Long.class, project));
    }

    @Test
    @DisplayName("REAL_CANONICAL_V1_POSTGRES_TESTING=PASS (server major 18, exact classpath Flyway inventory)")
    void postgresqlServerMajorIs18AndOnlyExactClasspathFlywayV1IsApplied() {
        Integer serverMajor = jdbc.queryForObject(
                "select current_setting('server_version_num')::integer / 10000", Integer.class);
        assertEquals(18, serverMajor, "H7 V2 matrix requires PostgreSQL server major 18");

        var applied = Arrays.stream(flyway.info().applied())
                .filter(info -> info.getVersion() != null)
                .toList();
        assertEquals(14, applied.size(), "canonical migration inventory");
        assertEquals("V5__creative_recipe_library.sql", applied.get(4).getScript());
        assertEquals("V6__creative_proposals.sql", applied.get(5).getScript());
        assertEquals("V7__native_worker_administration.sql", applied.get(6).getScript());
        assertEquals("V8__storyboard_versions.sql", applied.get(7).getScript());
        assertEquals("V9__creative_asset_versions.sql", applied.get(8).getScript());
        assertEquals("V10__durable_shot_generation_attempts.sql", applied.get(9).getScript());
        assertEquals("V11__generation_contact_proof.sql", applied.get(10).getScript());
        assertEquals("V12__bounded_read_sharing.sql", applied.get(11).getScript());
        assertEquals("V13__sharing_outcomes.sql", applied.get(12).getScript());
        assertEquals("V14__event_scope.sql", applied.get(13).getScript());
        assertEquals("V4__versioned_revision_shot_labels.sql", applied.get(3).getScript());
        assertEquals("V3__revision_shot_labels.sql", applied.get(2).getScript());
        assertEquals("V2__domain_schemas.sql", applied.get(1).getScript());
        assertEquals("1", applied.get(0).getVersion().getVersion());
        assertEquals("V1__baseline.sql", applied.get(0).getScript());
    }
}
