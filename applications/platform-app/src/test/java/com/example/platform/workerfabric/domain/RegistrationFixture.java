package com.example.platform.workerfabric.domain;

import com.example.platform.workerfabric.infrastructure.JooqWorkerFabricRegistrationBoundary;
import org.jooq.DSLContext;

/** Connect the registration loop to the real PostgreSQL boundary for the supplied test database. */
public final class RegistrationFixture {
    private RegistrationFixture() {}

    public static CompletedTaskOutputQuery completed(DSLContext db) {
        return new com.example.platform.workerfabric.infrastructure.JooqCompletedTaskOutputQuery(db);
    }

    public static WorkerFabricRegistrationBoundary durable(DSLContext dsl) {
        return new JooqWorkerFabricRegistrationBoundary(dsl);
    }
}
