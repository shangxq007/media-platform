package com.example.platform.runtime.mediatask;

import com.example.platform.execution.binding.BoundGraphReference;
import com.example.platform.workflow.temporal.mediatask.*;
import com.example.platform.workflow.temporal.RenderTaskQueue;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.client.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Real Temporal workflow/retry engine. Projection retries never repeat successful media execution. */
class MediaTaskTerminalProjectionTest {
    static final BoundGraphReference REF=new BoundGraphReference("tenant","job","ref","a".repeat(64),"b".repeat(64));
    static class Activities implements MediaTaskActivities {
            @Override
            public void failPlacement(BoundGraphReference reference,String tenantId,String code) { failTask(reference,tenantId,false); }
            @Override
            public com.example.platform.workflow.temporal.mediatask.NativeWorkerRoute locateRender(PreparedTaskRef prepared, String tenantId) {
                return new com.example.platform.workflow.temporal.mediatask.NativeWorkerRoute("selected", "READY");
            }

        final AtomicInteger execute=new AtomicInteger(),complete=new AtomicInteger(),failed=new AtomicInteger();
        boolean failExecution;
        public PreparedTaskRef prepareTask(BoundGraphReference ref,String tenant){return new PreparedTaskRef(tenant,ref.renderJobId(),ref.planRef(),ref.planDigest(),ref.expectedExecutableTaskGraphDigest(),List.of());}
        public MediaTaskWorkflowResult executeTask(PreparedTaskRef prepared,String tenant, String selected){execute.incrementAndGet();if(failExecution)throw new IllegalArgumentException("synthetic invalid execution");return new MediaTaskWorkflowResult(tenant,prepared.renderJobId(),prepared.planDigest(),prepared.expectedExecutableTaskGraphDigest(),List.of(),MediaTaskWorkflowResult.STATUS_EXECUTED);}
        public void completeTask(PreparedTaskRef prepared,MediaTaskWorkflowResult result,String tenant){if(complete.incrementAndGet()<3)throw new org.jooq.exception.DataAccessException("synthetic projection connection fault");}
        public void failTask(BoundGraphReference ref,String tenant,boolean cancelled){failed.incrementAndGet();}
    }
    @Test void staleDeliveryReselectsOnTheSharedQueueAndHistoryReplays() throws Exception {
        try (var env = TestWorkflowEnvironment.newInstance()) {
            var selections = new AtomicInteger();
            var deliveries = new java.util.concurrent.CopyOnWriteArrayList<String>();
            var activities = new Activities() {
                @Override public NativeWorkerRoute locateRender(PreparedTaskRef prepared, String tenant) {
                    return new NativeWorkerRoute(selections.incrementAndGet() == 1 ? "old" : "new", "READY");
                }
                @Override public MediaTaskWorkflowResult executeTask(PreparedTaskRef prepared, String tenant, String selected) {
                    deliveries.add(io.temporal.activity.Activity.getExecutionContext().getInfo().getActivityTaskQueue() + "/" + selected);
                    if ("old".equals(selected))
                        throw io.temporal.failure.ApplicationFailure.newNonRetryableFailure("SUPERSEDED_PROCESS", "NATIVE_ROUTE_CHANGED");
                    return super.executeTask(prepared, tenant, selected);
                }
            };
            var worker = env.newWorker(RenderTaskQueue.NAME);
            worker.registerWorkflowImplementationTypes(MediaTaskWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();
            var client = env.getWorkflowClient();
            var workflow = client.newWorkflowStub(MediaTaskWorkflow.class, WorkflowOptions.newBuilder()
                    .setWorkflowId("stale-process").setTaskQueue(RenderTaskQueue.NAME).build());
            assertEquals(MediaTaskWorkflowResult.STATUS_EXECUTED, workflow.run(REF, "tenant").status());
            assertEquals(List.of("media-platform-tasks/old", "media-platform-tasks/new"), deliveries);
            assertEquals(2, selections.get());
            assertEquals(1, activities.execute.get());
            assertEquals(0, activities.failed.get());
            var history = client.fetchHistory("stale-process");
            var queues = history.getEvents().stream().filter(event -> event.hasActivityTaskScheduledEventAttributes())
                    .map(event -> event.getActivityTaskScheduledEventAttributes().getTaskQueue().getName()).toList();
            assertFalse(queues.isEmpty());
            assertEquals(Set.of(RenderTaskQueue.NAME), Set.copyOf(queues));
            io.temporal.testing.WorkflowReplayer.replayWorkflowExecution(history, MediaTaskWorkflowImpl.class);
        }
    }

    @Test void transientProjectionFaultRetriesProjectionAndCompletesWithoutRenderingAgain() {
        try(var env=TestWorkflowEnvironment.newInstance()) {
            var activities=new Activities();var worker=env.newWorker(RenderTaskQueue.NAME);worker.registerWorkflowImplementationTypes(MediaTaskWorkflowImpl.class);worker.registerActivitiesImplementations(activities);env.start();
            var workflow=env.getWorkflowClient().newWorkflowStub(MediaTaskWorkflow.class,WorkflowOptions.newBuilder().setWorkflowId("projection-retry").setTaskQueue(RenderTaskQueue.NAME).build());
            assertEquals(MediaTaskWorkflowResult.STATUS_EXECUTED,workflow.run(REF,"tenant").status());
            assertEquals(1,activities.execute.get());assertEquals(3,activities.complete.get());assertEquals(0,activities.failed.get());
        }
    }
    @Test void executionFailureIsProjectedAndWorkflowNeverClaimsSuccess() {
        try(var env=TestWorkflowEnvironment.newInstance()) {
            var activities=new Activities();activities.failExecution=true;var worker=env.newWorker(RenderTaskQueue.NAME);worker.registerWorkflowImplementationTypes(MediaTaskWorkflowImpl.class);worker.registerActivitiesImplementations(activities);env.start();
            var workflow=env.getWorkflowClient().newWorkflowStub(MediaTaskWorkflow.class,WorkflowOptions.newBuilder().setWorkflowId("execution-failure").setTaskQueue(RenderTaskQueue.NAME).build());
            assertThrows(WorkflowFailedException.class,()->workflow.run(REF,"tenant"));assertEquals(1,activities.execute.get());assertEquals(0,activities.complete.get());assertEquals(1,activities.failed.get());
        }
    }
}
