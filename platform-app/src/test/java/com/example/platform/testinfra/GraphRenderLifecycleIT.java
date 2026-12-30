package com.example.platform.testinfra;

import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.shared.authorization.*;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import com.example.platform.artifact.app.ArtifactScope;
import com.example.platform.shared.test.*;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.render.api.GraphRenderLifecycle.*;
import com.example.platform.render.app.*;
import com.example.platform.render.api.event.*;
import com.example.platform.render.app.event.RenderOutboxEvents;
import com.example.platform.render.api.RenderTransactions;
import com.example.platform.render.infrastructure.*;
import com.example.platform.artifact.app.ArtifactPinFixture;
import com.example.platform.entitlement.app.*;
import com.example.platform.entitlement.app.QuotaFixture;
import com.example.platform.outbox.app.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Each case owns a real PG schema and drives Render's production methods and typed outbox codec. */
class GraphRenderLifecycleIT {
    static final String PLAN="a".repeat(64),GRAPH="b".repeat(64),TASK="c".repeat(64);
    @AfterEach void clear(){TenantContext.clear();}
    static class World implements AutoCloseable {
        final TestDatabaseSchema schema;
        final org.jooq.DSLContext db;
        final GraphRenderLifecycleService owner;
        final RenderJobRepository jobs;
        World() throws Exception {
            TenantContext.set("tenant-a");schema=TestDatabaseSchema.open(TestDatabaseConnectionProvider.fromControlledLaunch());
            schema.migrateApplication();
            var provider = TestDatabaseConnectionProvider.fromControlledLaunch();
            if (!provider.isIsolatedLocalResource() || !"pgsuite".equals(provider.runId()))
                throw new IllegalStateException("Graph fixture requires a fresh class-owned PG18 database");
            schema.dsl().execute("""
                    truncate identity.tenant, identity.workspace, artifacts.artifact, render.render_job,
                             render.render_job_status_history,
                             render.render_binding_inputs, infrastructure.outbox_events,
                             entitlement.quota_usage, entitlement.quota_usage_operation,
                             execution.platform_execution_result, execution.platform_execution_admission,
                             worker_fabric.wf_execution_backend_selection, worker_fabric.wf_execution_ownership_generation,
                             worker_fabric.wf_execution_attempt, worker_fabric.wf_completion_event,
                             worker_fabric.wf_task_ownership cascade
                    """);
            db=schema.dsl();
            db.execute("insert into identity.tenant(id,name,created_at) values('tenant-a','test',current_timestamp),('tenant-b','other',current_timestamp)");
            db.execute("insert into identity.project(id,tenant_id,name,created_at) values('project-a','tenant-a','test',current_timestamp),('project-b','tenant-b','other',current_timestamp)");
            db.execute("insert into render.render_job(id,project_id,tenant_id,timeline_snapshot_id,profile,status,initiator_type,initiator_id,initiator_tenant_id,created_at) values('job-a','project-a','tenant-a','snapshot','test','QUEUED','USER','user-a','tenant-a',current_timestamp),('job-b','project-b','tenant-b','snapshot','test','QUEUED','USER','user-b','tenant-b',current_timestamp)");
            db.execute("insert into worker_fabric.wf_execution_backend_selection(selection_id,task_id,backend,placement_authority_scope,active,selected_at) values('selection',?,'NATIVE_PULL_WORKER','PLATFORM_MANAGED',true,now())",TASK);
            db.execute("insert into worker_fabric.wf_execution_ownership_generation(task_id,generation,created_at) values(?,1,now())",TASK);
            db.execute("insert into worker_fabric.wf_execution_attempt(attempt_id,task_id,generation,backend,state,backend_selection_id,created_at,updated_at) values('task-attempt-1',?,1,'NATIVE_PULL_WORKER','CREATED','selection',now(),now())",TASK);
            jobs=new RenderJobRepository(db);
            var events=RenderTransactions.events(new OutboxEventService(db,3,mock(PostgresNotificationService.class),new OutboxEventRouter(List.of(new RenderOutboxEvents()))));
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(schema.connection(),true));
            var quota=QuotaFixture.usage(jdbc);
            owner=new GraphRenderLifecycleService(jobs,new GraphRenderExecutionRepository(db),new RenderStateTransitions(jobs,new RenderJobStatusHistoryRepository(db),events),events,ArtifactPinFixture.application(db),quota);
        }
        <T> T tx(java.util.function.Supplier<T> action) throws Exception {
            schema.connection().setAutoCommit(false);
            try{T value=action.get();schema.connection().commit();return value;}catch(RuntimeException e){schema.connection().rollback();throw e;}finally{schema.connection().setAutoCommit(true);}
        }
        Execution begin() throws Exception {return tx(()->owner.begin("tenant-a","job-a","plan-ref",PLAN,GRAPH,TASK));}
        Output output(){return new Output(TASK,"task-attempt-1",1,"artifact-final");}
        void artifact(String id,String tenant,String project,String job,String kind) {
            db.execute("insert into artifacts.artifact(id,tenant_id,project_id,render_job_id,content_digest,byte_length,media_type,artifact_kind,state,schema_version,created_at) values(?,?,?,?,?,1,'VIDEO',?,'AVAILABLE',1,current_timestamp)",id,tenant,project,job,"a".repeat(64),kind);
        }
        void ready(Execution e) throws Exception {tx(()->{owner.bindOutput(e,output());return null;});artifact("artifact-final","tenant-a","project-a","job-a","RENDER_MASTER");}
        String state(){return db.fetchOne("select status from render.render_job where id='job-a'").get("status",String.class);}
        int count(String table){return db.fetchCount(org.jooq.impl.DSL.table(table));}
        public void close() throws Exception{schema.close();}
    }
    @Test void artifactListingAndFanInAreBoundToDurableScopes() throws Exception {
        try (var w = new World()) {
            var queries = ArtifactPinFixture.query(w.db);
            var service = new com.example.platform.artifact.app.ArtifactApplicationService(
                    ArtifactPinFixture.application(w.db), queries);
            var scope = new ArtifactScope("tenant-a","project-a","job-a");
            assertEquals(0, service.countArtifacts(scope));
            assertTrue(service.listArtifacts(scope, 10).isEmpty());
            for (String id : List.of("one","two","three","mix")) {
                w.artifact(id, "tenant-a", "project-a", "job-a", "RENDER_MASTER");
            }
            w.artifact("foreign", "tenant-b", "project-b", "job-b", "RENDER_MASTER");
            var rows = service.listArtifacts(scope, 10);
            assertEquals(4, service.countArtifacts(scope));
            assertEquals(4, rows.size());
            assertEquals(Set.of("one","two","three","mix"), rows.stream()
                    .map(item -> item.artifactId().value()).collect(java.util.stream.Collectors.toSet()));
            assertEquals(rows.subList(0,2), service.listArtifacts(scope, 2));
            assertEquals(rows.subList(0,1), service.listArtifacts(scope, 0));
            for (var other : List.of(new ArtifactScope("tenant-a","project-b","job-a"),
                    new ArtifactScope("tenant-a","project-a","job-b"))) {
                assertTrue(service.listArtifacts(other, 10).isEmpty());
                assertEquals(0, service.countArtifacts(other));
            }
            var edges = new com.example.platform.artifact.app.ArtifactRelationRepository(w.db);
            var target = new com.example.platform.shared.identity.ArtifactId("mix");
            // The derived artifact is the source of GENERATED_FROM, each input is a target.
            for (String id : List.of("one","two","three","foreign")) {
                edges.save(new com.example.platform.artifact.domain.ArtifactRelation(
                        "rel-" + id, "mix", id, "GENERATED_FROM"));
            }
            assertEquals(4, edges.findOutgoingForOwnedArtifact("tenant-a", "mix").size());
            assertTrue(queries.listParents("tenant-b", target).isEmpty());
            assertTrue(queries.listChildren("tenant-b",
                    new com.example.platform.shared.identity.ArtifactId("foreign")).isEmpty());
            var upstream = queries.boundedAncestorTraversal("tenant-a", target, 2);
            assertEquals(3, upstream.size());
            assertEquals(Set.of("one","two","three"), upstream.stream()
                    .map(id -> id.value()).collect(java.util.stream.Collectors.toSet()));
            assertTrue(queries.boundedDescendantTraversal("tenant-a", target, 2).isEmpty());
            for (var id : upstream) {
                assertEquals(List.of(target), queries.boundedDescendantTraversal("tenant-a", id, 2));
            }
        }
    }

    @Test void sameProjectRetainsEachCompletedOutputAndRequiresItsOwnPinnedRevision() throws Exception {
        try (var w = new World()) {
            var projects = mock(ProjectReadQuery.class);
            var actors = mock(CanonicalActorResolver.class);
            var authorization = mock(AuthorizationDecisionPort.class, CALLS_REAL_METHODS);
            when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                    CanonicalActor.user("user-a", "tenant-a", Set.of(), "test")));
            when(projects.getProject("tenant-a", "project-a")).thenReturn(
                    new ProjectResponse("project-a", "tenant-a", "Project", "", "ACTIVE", java.time.Instant.EPOCH));
            when(authorization.decide(any())).thenReturn(AuthorizationDecision.allow("test"));
            var service = new RenderJobService(w.jobs, mock(com.example.platform.render.app.event.RenderLifecyclePublisher.class),
                    new RenderJobStatusHistoryRepository(w.db), null, projects, actors, authorization,
                    mock(RenderAcceptanceContextService.class));
            var query = new GraphAcceptedOutputQuery(new GraphRenderExecutionRepository(w.db));
            var first = new ArtifactScope("tenant-a", "project-a", "job-a");
            var second = new ArtifactScope("tenant-a", "project-a", "job-a2");
            var tenant = new Tenant("tenant-a");
            var project = new Project("project-a");
            w.jobs.pinRevision(new RenderJobKey(tenant, project, new Job("job-a")), "revision-1");
            var start = w.begin();
            w.ready(start);
            w.tx(() -> w.owner.complete(start, w.output()));
            String task = "d".repeat(64);
            w.db.execute("insert into render.render_job(id,project_id,tenant_id,timeline_snapshot_id,profile,status,initiator_type,initiator_id,initiator_tenant_id,created_at) values('job-a2','project-a','tenant-a','snapshot-2','test','QUEUED','USER','user-a','tenant-a',current_timestamp)");
            w.db.execute("insert into worker_fabric.wf_execution_backend_selection(selection_id,task_id,backend,placement_authority_scope,active,selected_at) values('selection2',?,'NATIVE_PULL_WORKER','PLATFORM_MANAGED',true,now())",task);
            w.db.execute("insert into worker_fabric.wf_execution_ownership_generation(task_id,generation,created_at) values(?,1,now())",task);
            w.db.execute("insert into worker_fabric.wf_execution_attempt(attempt_id,task_id,generation,backend,state,backend_selection_id,created_at,updated_at) values('task-attempt-2',?,1,'NATIVE_PULL_WORKER','CREATED','selection2',now(),now())",task);
            w.jobs.pinRevision(new RenderJobKey(tenant, project, new Job("job-a2")), "revision-2");
            var next = w.tx(() -> w.owner.begin("tenant-a","job-a2","plan-ref-2","e".repeat(64),"f".repeat(64),task));
            var output = new Output(task,"task-attempt-2",1,"artifact-second");
            w.tx(() -> { w.owner.bindOutput(next, output); return null; });
            w.artifact("artifact-second","tenant-a","project-a","job-a2","RENDER_MASTER");
            assertTrue(query.find(second).isEmpty());
            assertEquals("artifact-final", query.find(first).orElseThrow().value());
            w.tx(() -> w.owner.complete(next, output));
            assertEquals("artifact-second", query.find(second).orElseThrow().value());
            assertEquals("artifact-final", query.find(first).orElseThrow().value());
            var results = new com.example.platform.render.api.GraphRenderResultController(service);
            var result = results.result("tenant-a", "project-a", "job-a");
            assertEquals("artifact-final", result.finalArtifactId());
            assertEquals(start.attemptId(), result.attemptId());
            assertEquals(start.generation(), result.generation());
            assertNull(result.failureCode());
            var lifecycle = new com.example.platform.config.render.RenderJobLifecycleController(service)
                    .scopedLifecycle("tenant-a", "project-a", "job-a");
            assertEquals("revision-1", lifecycle.timelineRevisionId());
            assertEquals(result.finalArtifactId(), lifecycle.finalArtifactId());
            assertTrue(results.history("tenant-a", "project-a", "job-a").stream()
                    .anyMatch(item -> item.toStatus().equals("COMPLETED")));
            verify(projects, never()).listProjects(any());
            assertThrows(PlatformException.class, () -> results.history("tenant-a", "project-b", "job-a"));
            assertEquals("COMPLETED", result.status());
            assertEquals("artifact-second", results.result("tenant-a","project-a","job-a2").finalArtifactId());
            var job = service.getByIdAndProject("tenant-a","project-a","job-a");
            assertEquals("snapshot", job.timelineSnapshotId());
            assertEquals("test", job.profile());
            assertEquals("snapshot-2", service.getByIdAndProject("tenant-a","project-a","job-a2").timelineSnapshotId());
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var fields = new HashSet<String>();
            mapper.valueToTree(result).fieldNames().forEachRemaining(fields::add);
            assertEquals(Set.of("renderJobId","status","attemptId","generation","finalArtifactId","failureCode"), fields);
            for (String missing : List.of("absent", "job-b")) {
                assertThrows(PlatformException.class, () -> results.result("tenant-a","project-a",missing));
            }
            assertThrows(PlatformException.class, () -> results.result("tenant-a","project-b","job-a"));
            w.tx(() -> {
                service.requireIncrementalReference("tenant-a","project-a","job-a","revision-1");
                service.requireIncrementalReference("tenant-a","project-a","job-a2","revision-2");
                for (String bad : Arrays.asList(null, "", "revision-2", "snapshot")) {
                    assertThrows(PlatformException.class,
                            () -> service.requireIncrementalReference("tenant-a","project-a","job-a",bad));
                }
                assertThrows(PlatformException.class,
                        () -> service.requireIncrementalReference("tenant-a","project-a","job-a2","revision-1"));
                return null;
            });
        }
    }

    @Test void exactFinalOutputCompletesOnceWithQuotaAndTypedFacts() throws Exception {
        try(var w=new World()) {
            var e=w.begin();assertEquals("EXECUTING",w.state());assertEquals(e,w.begin());w.ready(e);
            var acceptedQuery=new GraphAcceptedOutputQuery(new GraphRenderExecutionRepository(w.db));
            var selected=new com.example.platform.artifact.app.ArtifactScope("tenant-a","project-a","job-a");
            assertTrue(acceptedQuery.find(selected).isEmpty());
            var accepted=w.tx(()->w.owner.complete(e,w.output()));
            assertEquals("artifact-final",acceptedQuery.find(selected).orElseThrow().value());
            assertEquals("snapshot",w.db.fetchOne("select timeline_snapshot_id from render.render_job where id='job-a'").get(0,String.class));
            assertTrue(acceptedQuery.find(new com.example.platform.artifact.app.ArtifactScope(
                    "tenant-a","project-b","job-a")).isEmpty());
            assertTrue(acceptedQuery.find(new com.example.platform.artifact.app.ArtifactScope(
                    "tenant-a","project-a","job-b")).isEmpty());
            assertThrows(com.example.platform.shared.web.PlatformException.class,()->acceptedQuery.find(
                    new com.example.platform.artifact.app.ArtifactScope("tenant-b","project-b","job-b")));
            assertEquals("artifact-final",accepted.artifactId().value());assertEquals("COMPLETED",w.state());
            assertEquals(1,w.count("entitlement.quota_usage_operation"));assertEquals(6,w.count("infrastructure.outbox_events"));
            assertEquals(1,w.db.fetchCount(org.jooq.impl.DSL.table("infrastructure.outbox_events"),org.jooq.impl.DSL.field("event_type").eq("render.job.completed")));
            assertEquals(accepted,w.tx(()->w.owner.complete(e,w.output())));assertEquals(1,w.count("entitlement.quota_usage_operation"));assertEquals(6,w.count("infrastructure.outbox_events"));
            var status=w.owner.find("tenant-a","project-a","job-a").orElseThrow();assertEquals("artifact-final",status.finalArtifactId());assertEquals("COMPLETED",status.status());
        }
    }
    @Test void outboxFailureRollsBackTerminalOutputQuotaAndStateAndCanRetry() throws Exception {
        try(var w=new World()) {
            var e=w.begin();w.ready(e);
            w.db.execute("create function reject_completion() returns trigger language plpgsql as $$ begin if new.event_type='render.job.completed' then raise exception 'synthetic terminal outbox fault'; end if;return new;end $$");
            w.db.execute("create trigger reject_completion before insert on infrastructure.outbox_events for each row execute function reject_completion()");
            assertThrows(org.jooq.exception.DataAccessException.class,()->w.tx(()->w.owner.complete(e,w.output())));
            assertEquals("EXECUTING",w.state());assertNull(w.owner.find("tenant-a","project-a","job-a").orElseThrow().finalArtifactId());assertEquals(0,w.count("entitlement.quota_usage_operation"));assertEquals(3,w.count("infrastructure.outbox_events"));
            w.db.execute("drop trigger reject_completion on infrastructure.outbox_events");w.tx(()->w.owner.complete(e,w.output()));assertEquals("COMPLETED",w.state());assertEquals(1,w.count("entitlement.quota_usage_operation"));
        }
    }
    @Test void staleGraphAttemptGenerationAndOutputCannotConsumeQuotaOrPublish() throws Exception {
        try(var w=new World()) {
            var e=w.begin();w.ready(e);
            var stale=new Execution(e.tenantId(),e.projectId(),e.jobId(),e.planRef(),e.planDigest(),e.graphDigest(),"old-attempt",e.generation()+1,e.finalTaskId());
            assertThrows(IllegalArgumentException.class,()->w.tx(()->w.owner.complete(stale,w.output())));
            assertThrows(IllegalArgumentException.class,()->w.tx(()->w.owner.complete(e,new Output(TASK,"old-task-attempt",2,"artifact-final"))));
            assertThrows(IllegalArgumentException.class,()->w.tx(()->{w.owner.bindOutput(e,new Output(TASK,"task-attempt-1",1,"different-artifact"));return null;}));
            assertEquals("EXECUTING",w.state());assertEquals(0,w.count("entitlement.quota_usage_operation"));assertEquals(3,w.count("infrastructure.outbox_events"));
        }
    }
    @Test void wrongTenantProjectJobAndIntermediateArtifactNeverBecomeFinal() throws Exception {
        try(var w=new World()) {
            var e=w.begin();w.tx(()->{w.owner.bindOutput(e,w.output());return null;});
            w.artifact("artifact-final","tenant-b","project-b","job-b","RENDER_MASTER");
            assertThrows(IllegalArgumentException.class,()->w.tx(()->w.owner.complete(e,w.output())));
            TenantContext.set("tenant-b");assertThrows(RuntimeException.class,()->w.owner.find("tenant-a","project-a","job-a"));TenantContext.set("tenant-a");
            assertTrue(w.owner.find("tenant-a","project-b","job-a").isEmpty());assertEquals(0,w.count("entitlement.quota_usage_operation"));assertEquals("EXECUTING",w.state());
        }
        try(var w=new World()) {var e=w.begin();w.tx(()->{w.owner.bindOutput(e,w.output());return null;});w.artifact("artifact-final","tenant-a","project-a","job-a","DERIVED_MEDIA");assertThrows(IllegalStateException.class,()->w.tx(()->w.owner.complete(e,w.output())));assertEquals(0,w.count("entitlement.quota_usage_operation"));}
    }
    @Test void failureAndCancellationAreTerminalAndRejectLateSuccess() throws Exception {
        for(boolean cancelled:List.of(false,true))try(var w=new World()) {
            var e=w.begin();w.ready(e);w.tx(()->{w.owner.fail("tenant-a","job-a","plan-ref",PLAN,GRAPH,cancelled);return null;});
            assertEquals(cancelled ? "GRAPH_CANCELLED" : "GRAPH_EXECUTION_FAILED",
                    w.jobs.findResult("tenant-a", "project-a", "job-a").orElseThrow().failureCode());
            assertEquals(cancelled?"CANCELLED":"FAILED",w.state());int facts=w.count("infrastructure.outbox_events");
            assertThrows(IllegalArgumentException.class,()->w.tx(()->w.owner.complete(e,w.output())));
            w.tx(()->{w.owner.fail("tenant-a","job-a","plan-ref",PLAN,GRAPH,cancelled);return null;});assertEquals(facts,w.count("infrastructure.outbox_events"));assertEquals(0,w.count("entitlement.quota_usage_operation"));
        }
    }
    @Test void dispatchOrPreparationFailureLeavesVisibleFailedJobInsteadOfQueued() throws Exception {
        try(var w=new World()) {w.tx(()->{w.owner.fail("tenant-a","job-a","plan-ref",PLAN,GRAPH,false);return null;});assertEquals("FAILED",w.state());assertEquals(0,w.count("entitlement.quota_usage_operation"));assertEquals(2,w.count("infrastructure.outbox_events"));
            assertEquals(1, w.count("render.render_job_status_history"));
            var beforeAttempt = w.jobs.findResult("tenant-a", "project-a", "job-a").orElseThrow();
            assertEquals("GRAPH_EXECUTION_FAILED", beforeAttempt.failureCode());
            assertNull(beforeAttempt.attemptId());
            w.db.execute("update render.render_job set error_message='private-detail' where id='job-a'");
            w.db.execute("update render.render_job_status_history set error_code='private-detail' where job_id='job-a'");
            assertNull(w.jobs.findResult("tenant-a", "project-a", "job-a").orElseThrow().failureCode());
            new RenderJobStatusHistoryRepository(w.db).record(
                    "job-a", "QUEUED", "FAILED", null, "GRAPH_EXECUTION_FAILED");
            assertEquals(2, w.count("render.render_job_status_history"));
            assertNull(w.jobs.findResult("tenant-a", "project-a", "job-a").orElseThrow().failureCode());
            assertTrue(w.jobs.findResult("tenant-b", "project-a", "job-a").isEmpty());
            assertTrue(w.jobs.findResult("tenant-a", "project-b", "job-a").isEmpty());
        }
    }
    @Test void sourceFactsAreScopedIdempotentAndImmutable() throws Exception {
        try (var w = new World()) {
            String hash = "d".repeat(64);
            w.db.execute("insert into artifacts.artifact(id,tenant_id,project_id,workspace_id,content_digest,byte_length,media_type,artifact_kind,state,schema_version,created_at) values ('source-facts','tenant-a','project-a','workspace-a',?,10,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())", hash);
            com.example.platform.artifact.app.SourceFactAssertions.verify(w.db, hash);
        }
    }
}
