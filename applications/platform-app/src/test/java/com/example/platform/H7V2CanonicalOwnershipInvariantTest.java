package com.example.platform;

import com.example.platform.migration.CanonicalRevisionTransactions;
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

        CanonicalMigrationInventory.assertApplied(flyway.info().all());
    }
}
