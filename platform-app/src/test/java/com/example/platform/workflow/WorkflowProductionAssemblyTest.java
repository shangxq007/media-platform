package com.example.platform.workflow;

import static org.assertj.core.api.Assertions.*;

import com.example.platform.outbox.app.*;
import com.example.platform.WorkflowWorkerFixture;
import com.example.platform.identity.api.authorization.WorkflowActors;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.workflow.definition.app.UserWorkflowDefinitionService;
import com.example.platform.workflow.definition.domain.*;
import com.example.platform.workflow.plan.*;
import com.example.platform.workflow.run.*;
import com.example.platform.workflow.temporal.*;

import io.temporal.client.*;
import io.temporal.worker.WorkerFactory;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * The API admits a real member request. The separate non-web worker owns its projections.
 */
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles({"test", "preview", "temporal"})
@TestPropertySource(
        properties = {
            "spring.temporal.connection.target=${EP07_TEMPORAL_TARGET:127.0.0.1:17233}",
            "spring.temporal.namespace=default",
            "app.temporal.namespace=default",
            "app.temporal.fail-on-missing-worker=true",
            "app.outbox.dispatcher-enabled=false",
            "storage.s3.enabled=false"
        })
class WorkflowProductionAssemblyTest extends PostgresTestContainerSupport {
    @Autowired
    WorkflowProductionAssemblyTest(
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

    @Test
    void productionProfileDiscoversAndExecutesItsPersistedPlan() throws Exception {
        assertThat(context.getBeansOfType(WorkerFactory.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("API");
        var identities = new WorkflowActors(jdbc, context);
        var actor = identities.provision();
        var target = context.getEnvironment().getRequiredProperty("spring.temporal.connection.target");
        try (var worker = WorkflowWorkerFixture.start(
                jdbcUrl(), username(), password(), manualMaxPoolSize(), target, client.getOptions().getNamespace())) {
            assertThat(worker.getParent()).isNull();
            assertThat(worker.getEnvironment().getProperty("platform.runtime.role")).isEqualTo("WORKFLOW_WORKER");
            assertThat(worker.getBeansOfType(WorkflowRunService.class)).isEmpty();
            assertThat(worker.getBeansOfType(WorkflowActivities.class)).isEmpty();
            assertThat(worker.getBeansOfType(WorkerFactory.class)).hasSize(1);
            var workers = worker.getBean(WorkerFactory.class);
            assertThat(workers.getWorker("workflow-process")).isNotNull();
            assertThat(workers.getWorker("shot-delivery-v1")).isNotNull();
            assertThat(workers.getWorker("creative-process-v1")).isNotNull();
            assertThat(workers.tryGetWorker("media-platform-tasks")).isNull();
            assertThat(workers.isStarted()).isTrue();
            String[] run = new String[1];
            identities.as(actor.user(), () -> run[0] = admitTimer(actor));
            var accepted = store.require(run[0]);
            assertThat(accepted.status()).isEqualTo("ACCEPTED");
            assertThat(accepted.tenantId()).isEqualTo(actor.tenant());
            assertThat(accepted.workspaceId()).isEqualTo(actor.workspace());
            assertThat(accepted.projectId()).isEqualTo(actor.project());
            String eventId = jdbc.queryForObject(
                    "select id from infrastructure.outbox_events where aggregate_id=? and event_type='workflow.run.start'",
                    String.class, accepted.id());
            try (var dispatcher = new OutboxEventDispatcher(outbox, context, router, 3, metrics)) {
                assertThat(dispatcher.processOnce(eventId)).isTrue();
            }
            var stub = client.newUntypedWorkflowStub(WorkflowDispatch.workflowId(accepted.id()));
            stub.getResult(30, TimeUnit.SECONDS, Map.class);
            assertThat(stub.describe().getMemo("planDigest", String.class)).isEqualTo(accepted.workflowPlanDigest());
            assertThat(store.require(accepted.id()).status()).isEqualTo("SUCCEEDED");
            assertThat(jdbc.queryForObject(
                    "select count(*) from workflow.workflow_run_step where run_id=? and status='COMPLETED'",
                    Integer.class, accepted.id())).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                    "select wait_kind from workflow.workflow_run_step where run_id=?", String.class, accepted.id()))
                    .isEqualTo("TIMER");
            assertThat(jdbc.queryForObject(
                    "select status from infrastructure.outbox_events where id=?", String.class, eventId))
                    .isEqualTo("PROCESSED");
        }
    }

    private String admitTimer(WorkflowActors.Actors actor) {
        var node = new WorkflowPlan.Node(
                "wait", WorkflowPlan.Kind.WAIT, null, new WorkflowPlan.Wait(WorkflowPlan.WaitKind.TIMER, 1),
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
