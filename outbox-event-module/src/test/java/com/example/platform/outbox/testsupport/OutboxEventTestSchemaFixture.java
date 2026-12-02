package com.example.platform.outbox.testsupport;

import org.jooq.DSLContext;

public final class OutboxEventTestSchemaFixture {

    private OutboxEventTestSchemaFixture() {}

    public static void createSchema(DSLContext dsl) {
        dsl.connection(connection -> org.flywaydb.core.Flyway.configure()
                .dataSource(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true))
                .locations(OutboxEventTestSchemaFixture.class.getResource("/db/migration/V1__baseline.sql") != null
                        ? "classpath:db/migration" : "filesystem:../platform-app/src/main/resources/db/migration")
                .load().migrate());
    }

    public static void truncate(DSLContext dsl) {
        dsl.execute("TRUNCATE TABLE infrastructure.outbox_events RESTART IDENTITY CASCADE");
    }
}
