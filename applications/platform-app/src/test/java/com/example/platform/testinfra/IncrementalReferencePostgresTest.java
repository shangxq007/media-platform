package com.example.platform.testinfra;

import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import com.example.platform.render.domain.RenderJobStatus;
import com.example.platform.render.infrastructure.RenderJobRepository;
import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Real PG18 owner FK and immutable reference pin; no alternate Job state machine. */
class IncrementalReferencePostgresTest {
    @Test
    void concurrentTransitionsCommitOnlyOnce() throws Exception {
        var key = new RenderJobKey(new Tenant("tenant-a"), new Project("project-a"), new Job("job-a"));
        var ready = new java.util.concurrent.CyclicBarrier(2);
        try (var w = new GraphRenderLifecycleIT.World();
             var connection = TestDatabaseConnectionProvider.fromControlledLaunch().openConnection();
             var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var other = new RenderJobRepository(org.jooq.impl.DSL.using(connection, org.jooq.SQLDialect.POSTGRES));
            assertEquals(0, other.compareAndSetStatus(new RenderJobKey(key.tenant(), new Project("project-b"), key.job()),
                    RenderJobStatus.QUEUED, RenderJobStatus.CANCELLED));
            assertEquals(0, other.compareAndSetStatus(new RenderJobKey(new Tenant("tenant-b"), key.project(), key.job()),
                    RenderJobStatus.QUEUED, RenderJobStatus.CANCELLED));
            var cancel = pool.submit(() -> {
                ready.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return w.jobs.compareAndSetStatus(key, RenderJobStatus.QUEUED, RenderJobStatus.CANCELLED);
            });
            var start = pool.submit(() -> {
                ready.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return other.compareAndSetStatus(key, RenderJobStatus.QUEUED, RenderJobStatus.SELECTING_PROVIDER);
            });
            assertEquals(1, cancel.get() + start.get());
            assertEquals(cancel.get() == 1 ? "CANCELLED" : "SELECTING_PROVIDER", w.state());
        }
    }

    @Test void databaseRejectsCrossTenantReferenceEvenForSameAdministratorConnection() throws Exception {
        try(var w=new GraphRenderLifecycleIT.World()) {
            assertThrows(org.jooq.exception.DataAccessException.class,()->w.tx(()->{
                w.db.execute("update render.render_job set incremental_reference_job_id='job-b' where id='job-a'");return null;
            }));
            assertNull(w.db.fetchOne("select incremental_reference_job_id from render.render_job where id='job-a'").get(0));
        }
    }
    @Test void referenceCannotBeReboundAfterPreparationCommit() throws Exception {
        try(var w=new GraphRenderLifecycleIT.World()) {
            w.db.execute("insert into render.render_job(id,project_id,tenant_id,timeline_snapshot_id,profile,status,initiator_type,initiator_id,initiator_tenant_id,created_at) values('reference-a','project-a','tenant-a','snapshot','test','COMPLETED','USER','user-a','tenant-a',now())");
            w.tx(()->{w.jobs.markGraphPreparation("tenant-a","job-a");w.jobs.graphPreparationStage("tenant-a","job-a",com.example.platform.render.api.GraphRenderLifecycle.PreparationStage.DISPATCH);w.jobs.pinIncrementalReference(new RenderJobKey(new Tenant("tenant-a"), new Project("project-a"), new Job("job-a")),new Job("reference-a"));return null;});
            assertThrows(IllegalStateException.class,()->w.tx(()->{w.jobs.pinIncrementalReference(new RenderJobKey(new Tenant("tenant-a"), new Project("project-a"), new Job("job-a")),new Job("job-b"));return null;}));
            assertEquals("reference-a",w.db.fetchOne("select incremental_reference_job_id from render.render_job where id='job-a'").get(0));
        }
    }
}
