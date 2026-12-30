package com.example.platform.workflow;

import static org.assertj.core.api.Assertions.*;

import com.example.platform.outbox.app.*;
import com.example.platform.identity.api.authorization.WorkflowActors;
import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.*;
import com.example.platform.workflow.plan.*;
import com.example.platform.workflow.run.*;
import com.example.platform.workflow.temporal.*;

import io.temporal.client.*;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** Exercise real admission and persistence through the workflow owner's own test surface. */
public final class WorkflowTimerAssertions {
    @Autowired
    WorkflowTimerAssertions(
            WorkflowRunService runs,
            WorkflowClient client,
            JdbcTemplate jdbc,
            WorkflowRunStore store,
            UserWorkflowDefinitionService definitions,
            OutboxEventService outbox,
            OutboxEventRouter router,
            org.springframework.context.ApplicationContext context,
            io.micrometer.core.instrument.MeterRegistry metrics) {
        this.runs = runs;
        this.client = client;
        this.jdbc = jdbc;
        this.store = store;
        this.definitions = definitions;
        this.outbox = outbox;
        this.router = router;
        this.context = context;
        this.metrics = metrics;
    }

    private final WorkflowRunService runs;
    private final WorkflowClient client;
    private final JdbcTemplate jdbc;
    private final WorkflowRunStore store;
    private final UserWorkflowDefinitionService definitions;
    private final OutboxEventService outbox;
    private final OutboxEventRouter router;
    private final org.springframework.context.ApplicationContext context;
    private final io.micrometer.core.instrument.MeterRegistry metrics;

    public void verifyTimer(org.springframework.context.ApplicationContext worker) throws Exception {
        assertThat(worker.getBeansOfType(WorkflowRunService.class)).isEmpty();
        assertThat(worker.getBeansOfType(WorkflowActivities.class)).isEmpty();
        var identities = new WorkflowActors(jdbc, context);
        var accepted = start(identities, identities.provision(), new WorkflowPlan.Wait(WorkflowPlan.WaitKind.TIMER, 1));
        complete(accepted, "TIMER");
    }

    public void verifyApprovalRestart(
            java.util.function.Supplier<org.springframework.context.ConfigurableApplicationContext> launch)
            throws Exception {
        var identities = new WorkflowActors(jdbc, context);
        var actor = identities.provision();
        var step = WorkflowStepIdentity.root("wait");
        WorkflowRunStore.Run accepted;
        io.temporal.worker.WorkerFactory original;
        String first;
        try (var worker = launch.get()) {
            original = worker.getBean(io.temporal.worker.WorkerFactory.class);
            assertThat(original.isStarted()).isTrue();
            accepted = start(identities, actor, new WorkflowPlan.Wait(WorkflowPlan.WaitKind.APPROVAL, 120_000));
            org.awaitility.Awaitility.await().atMost(30, TimeUnit.SECONDS).until(() ->
                    store.waitProjection(accepted.id(), step).stream().anyMatch(r -> "WAITING".equals(r.get("status"))));
            first = client.newUntypedWorkflowStub(WorkflowDispatch.workflowId(accepted.id())).describe().getFirstRunId();
        }
        original.awaitTermination(15, TimeUnit.SECONDS);
        assertThat(original.isTerminated()).isTrue();
        assertThat(store.require(accepted.id()).status()).isEqualTo("RUNNING");
        identities.as(actor.user(), () -> {
            runs.release(actor.tenant(), accepted.id(), step, "approved", true);
            runs.release(actor.tenant(), accepted.id(), step, "approved", true);
        });
        try (var worker = launch.get()) {
            var replacement = worker.getBean(io.temporal.worker.WorkerFactory.class);
            assertThat(replacement).isNotSameAs(original);
            assertThat(replacement.isStarted()).isTrue();
            dispatch(accepted.id(), "workflow.run.control");
            complete(accepted, "APPROVAL");
            assertThat(client.newUntypedWorkflowStub(WorkflowDispatch.workflowId(accepted.id())).describe().getFirstRunId())
                    .isEqualTo(first);
            assertThat(store.waitProjection(accepted.id(), step)).singleElement()
                    .satisfies(row -> assertThat(row).containsEntry("approved", true).containsEntry("release_id", "approved"));
        }
    }

    private WorkflowRunStore.Run start(WorkflowActors identities, WorkflowActors.Actors actor, WorkflowPlan.Wait wait) {
        String[] run = new String[1];
        identities.as(actor.user(), () -> run[0] = admit(actor, wait));
        var accepted = store.require(run[0]);
        assertThat(accepted.status()).isEqualTo("ACCEPTED");
        assertThat(accepted.tenantId()).isEqualTo(actor.tenant());
        assertThat(accepted.workspaceId()).isEqualTo(actor.workspace());
        assertThat(accepted.projectId()).isEqualTo(actor.project());
        dispatch(accepted.id(), "workflow.run.start");
        return accepted;
    }

    private void dispatch(String run, String type) {
        String eventId = jdbc.queryForObject(
                "select id from infrastructure.outbox_events where aggregate_id=? and event_type=?",
                String.class, run, type);
        try (var dispatcher = new OutboxEventDispatcher(outbox, context, router, 3, metrics)) {
            assertThat(dispatcher.processOnce(eventId)).isTrue();
        }
        assertThat(jdbc.queryForObject(
                "select status from infrastructure.outbox_events where id=?", String.class, eventId))
                .isEqualTo("PROCESSED");
    }

    private void complete(WorkflowRunStore.Run accepted, String kind) throws Exception {
        var stub = client.newUntypedWorkflowStub(WorkflowDispatch.workflowId(accepted.id()));
        stub.getResult(30, TimeUnit.SECONDS, Map.class);
        assertThat(stub.describe().getMemo("planDigest", String.class)).isEqualTo(accepted.workflowPlanDigest());
        assertThat(store.require(accepted.id()).status()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject(
                "select count(*) from workflow.workflow_run_step where run_id=? and status='COMPLETED'",
                Integer.class, accepted.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select wait_kind from workflow.workflow_run_step where run_id=?", String.class, accepted.id()))
                .isEqualTo(kind);
    }

    private String admit(WorkflowActors.Actors actor, WorkflowPlan.Wait wait) {
        var node = new WorkflowPlan.Node(
                "wait", WorkflowPlan.Kind.WAIT, null, wait,
                0, 0, null, null, null, null, null, null);
        var declaration = new UserWorkflowDefinitionNode(
                "wait", WorkflowNodeType.WAIT, "wait", "workflow.node.v2",
                new UserWorkflowDefinitionNode.VersionedJsonDocument(2, RunJson.write(node)),
                List.of(), List.of(), UserWorkflowDefinitionNode.ErrorPolicy.FAIL);
        var definition = definitions.create(
                actor.tenant(), actor.project(), "assembly", null, List.of(declaration), List.of(), List.of(),
                UserWorkflowTriggerBinding.manual(), 2, actor.user());
        var id = definition.definitionId();
        assertThat(definitions.validate(actor.tenant(), id, definition.version(), actor.user()).valid()).isTrue();
        var published = definitions.publish(actor.tenant(), id, definition.version(), 2, actor.user());
        var plan = new WorkflowPlanCompiler().compile(published);
        var started = runs.start(actor.tenant(), new WorkflowRunService.Start(
                id.value(), published.version().versionNumber(), actor.project(), UUID.randomUUID().toString(), "{}"));
        assertThat(store.require(started.id()).workflowPlanDigest()).isEqualTo(new WorkflowPlanCodec().digest(plan));
        return started.id();
    }
}
