package com.example.platform.render.app;

import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.platform.render.domain.RenderJobStatus;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.example.platform.render.app.event.RenderLifecyclePublisher;

class StaleRenderJobCompensatorTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private RenderJobStatusHistoryRepository historyRepository;
    private RenderLifecyclePublisher eventPublisher;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
        dsl.execute("insert into identity.tenant(id,name,created_at) values('tenant_1','test',now())");
        dsl.execute("insert into identity.project(id,tenant_id,name,created_at) values('proj_1','tenant_1','test',now())");
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        historyRepository = new RenderJobStatusHistoryRepository(dsl);
        eventPublisher = mock(RenderLifecyclePublisher.class);
    }

    private StaleRenderJobCompensator createCompensator(boolean enabled) {
        var jobs = new com.example.platform.render.infrastructure.RenderJobRepository(dsl);
        var service = new StaleRenderJobCompensationService(dsl, jobs,
                new com.example.platform.render.infrastructure.GraphRenderExecutionRepository(dsl),
                new RenderStateTransitions(jobs, historyRepository, eventPublisher), eventPublisher);
        return new StaleRenderJobCompensator(service, enabled);
    }

    private void insertJob(String jobId, String projectId, RenderJobStatus status, OffsetDateTime createdAt) {
        dsl.insertInto(table("render.render_job"))
                .columns(field("id"), field("project_id"), field("tenant_id"),
                        field("timeline_snapshot_id"), field("profile"),
                        field("status"), field("created_at"), field("initiator_type"),
                        field("initiator_id"), field("initiator_tenant_id"))
                .values(jobId, projectId, "tenant_1",
                        "snap_" + jobId, "default_1080p",
                        status.name(), createdAt, "USER", "test-principal-p1", "tenant_1")
                .execute();
    }

    @Test
    void oldSelectionIsNotEvidenceOfAbandonment() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(1));
        insertJob("stale_sp", "proj_1", RenderJobStatus.SELECTING_PROVIDER, old);

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("stale_sp")).fetchMaps();
        assertEquals(1, rows.size());
        assertEquals("SELECTING_PROVIDER", rows.get(0).get("status"));
        assertTrue(historyRepository.findByJobId("stale_sp").isEmpty());
        org.mockito.Mockito.verifyNoInteractions(eventPublisher);
    }

    @Test
    void oldExecutionIsNotEvidenceOfLeaseLoss() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(2));
        insertJob("stale_exec", "proj_1", RenderJobStatus.EXECUTING, old);

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("stale_exec")).fetchMaps();
        assertEquals("EXECUTING", rows.get(0).get("status"));
    }

    @Test
    void doesNotCompensateRecentJobs() {
        OffsetDateTime recent = OffsetDateTime.now().minus(Duration.ofMinutes(5));
        insertJob("recent_job", "proj_1", RenderJobStatus.SELECTING_PROVIDER, recent);

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("recent_job")).fetchMaps();
        assertEquals("SELECTING_PROVIDER", rows.get(0).get("status"));
    }

    @Test
    void doesNotCompensateCompletedJobs() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(1));
        insertJob("completed_job", "proj_1", RenderJobStatus.COMPLETED, old);

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("completed_job")).fetchMaps();
        assertEquals("COMPLETED", rows.get(0).get("status"));
    }

    @Test
    void doesNotCompensateFailedJobs() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(1));
        insertJob("failed_job", "proj_1", RenderJobStatus.FAILED, old);

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("failed_job")).fetchMaps();
        assertEquals("FAILED", rows.get(0).get("status"));
    }

    @Test
    void disabledCompensatorDoesNothing() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(1));
        insertJob("stale_disabled", "proj_1", RenderJobStatus.SELECTING_PROVIDER, old);

        StaleRenderJobCompensator compensator = createCompensator(false);
        compensator.compensateStaleJobs();

        var rows = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("stale_disabled")).fetchMaps();
        assertEquals("SELECTING_PROVIDER", rows.get(0).get("status"));
        verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any(com.example.platform.render.api.event.RenderJobFailedEvent.class));
    }

    @Test
    void multipleOldExecutionsDoNotGrantTerminalAuthority() {
        OffsetDateTime old = OffsetDateTime.now().minus(Duration.ofHours(1));
        insertJob("stale_1", "proj_1", RenderJobStatus.SELECTING_PROVIDER, old);
        insertJob("stale_2", "proj_1", RenderJobStatus.EXECUTING, old);
        insertJob("fresh_1", "proj_1", RenderJobStatus.SELECTING_PROVIDER, OffsetDateTime.now());

        StaleRenderJobCompensator compensator = createCompensator(true);
        compensator.compensateStaleJobs();

        var stale1 = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("stale_1")).fetchMaps();
        var stale2 = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("stale_2")).fetchMaps();
        var fresh = dsl.select().from(table("render.render_job"))
                .where(field("id").eq("fresh_1")).fetchMaps();

        assertEquals("SELECTING_PROVIDER", stale1.get(0).get("status"));
        assertEquals("EXECUTING", stale2.get(0).get("status"));
        assertEquals("SELECTING_PROVIDER", fresh.get(0).get("status"));
    }
}
