package com.example.platform.render.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.example.platform.render.domain.RenderJobStatus;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.OffsetDateTime;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.example.platform.render.app.event.RenderLifecyclePublisher;

import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.table;

class StaleRenderJobCompensationServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private StaleRenderJobCompensationService service;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        dsl.execute("insert into identity.tenant(id,name,created_at) values('t1','test',now())");
        dsl.execute("insert into identity.project(id,tenant_id,name,created_at) values('p1','t1','test',now())");
        var jobs = new com.example.platform.render.infrastructure.RenderJobRepository(dsl);
        var events = mock(RenderLifecyclePublisher.class);
        service = new StaleRenderJobCompensationService(dsl, jobs,
                new com.example.platform.render.infrastructure.GraphRenderExecutionRepository(dsl),
                new RenderStateTransitions(jobs, new RenderJobStatusHistoryRepository(dsl), events), events);
    }

    @Test
    void restartDoesNotFailAnExecutionWithoutLossOfAuthority() {
        insertJob("job1", RenderJobStatus.EXECUTING, OffsetDateTime.now());
        new StaleRenderJobStartupListener(service).compensateOnStartup();
        assertEquals(0, service.compensate());
        assertEquals("EXECUTING", dsl.select(field("status", String.class))
                .from(table("render.render_job"))
                .where(field("id").eq("job1"))
                .fetchOne()
                .value1());
    }

    private void insertJob(String id, RenderJobStatus status, OffsetDateTime createdAt) {
        dsl.insertInto(table("render.render_job"))
                .columns(field("id"), field("project_id"), field("tenant_id"),
                        field("timeline_snapshot_id"), field("profile"), field("status"), field("created_at"),
                        field("initiator_type"), field("initiator_id"), field("initiator_tenant_id"))
                .values(id, "p1", "t1", "snap", "prof", status.name(), createdAt,
                        "USER", "test-principal-p1", "t1")
                .execute();
    }
}
