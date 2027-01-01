package com.example.platform.workflow.temporal.mediatask;

import com.example.platform.workflow.temporal.RenderTaskQueue;
import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.TimeoutFailure;
import io.temporal.api.enums.v1.TimeoutType;
import io.temporal.common.RetryOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.*;
import java.time.Duration;

/** Durable dispatch/retry only; no purpose-specific task state or Artifact completion authority. */
@WorkflowImpl(taskQueues=RenderTaskQueue.NAME)
public class CapabilityExecutionWorkflowImpl implements CapabilityExecutionWorkflow {
    private final CapabilityExecutionActivities activities=Workflow.newActivityStub(CapabilityExecutionActivities.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(2)).setHeartbeatTimeout(Duration.ofSeconds(15))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).setInitialInterval(Duration.ofSeconds(1))
                            .setDoNotRetry(IllegalArgumentException.class.getName(),java.util.concurrent.CancellationException.class.getName()).build()).build());
    private final CapabilityExecutionActivities terminal=Workflow.newActivityStub(CapabilityExecutionActivities.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(1))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumInterval(Duration.ofSeconds(30)).build()).build());
    @Override public String run(String tenant,String project,String execution,long generation) {
        try {
            int routing=Workflow.getVersion("native-capability-routing-v1",Workflow.DEFAULT_VERSION,1);
            return NativeWorkerRouting.dispatch(routing, () -> {
                activities.executeCapability(tenant, project, execution, generation, null);
                return execution;
            }, () -> {
                dispatch(tenant, project, execution, generation);
                return execution;
            });
        } catch(io.temporal.failure.TemporalFailure failure) {
            boolean cancelled=CancellationScope.current().isCancelRequested();
            Workflow.newDetachedCancellationScope(()->terminal.failCapability(tenant,project,execution,generation,
                    cancelled,java.util.Objects.requireNonNullElse(NativeWorkerRouting.failureCode(failure),"CAPABILITY_EXECUTION_FAILED"))).run();
            throw failure;
        }
    }

    // A retry after process loss needs a fresh placement. Keep the original history markers and attempt limit.
    private void dispatch(String tenant, String project, String execution, long generation) {
        boolean reselect = Workflow.getVersion("capability-reselect-v1", Workflow.DEFAULT_VERSION, 1) == 1;
        var options = ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(2))
                .setHeartbeatTimeout(Duration.ofSeconds(15))
                .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(reselect ? 1 : 3)
                        .setDoNotRetry(IllegalArgumentException.class.getName()).build()).build();
        for (int attempt = 1; ; attempt++) {
            try {
                NativeWorkerRouting.run(() -> activities.locateCapability(tenant, project, execution, generation), selected -> {
                    Workflow.newActivityStub(CapabilityExecutionActivities.class, NativeWorkerRouting.onMediaQueue(options))
                            .executeCapability(tenant, project, execution, generation, selected);
                    return execution;
                });
                return;
            } catch (ActivityFailure failure) {
                if (!reselect || attempt >= 3 || !retryExecution(failure)) throw failure;
                Workflow.sleep(Duration.ofSeconds(attempt));
            }
        }
    }

    static boolean retryExecution(ActivityFailure failure) {
        if (!"ExecuteCapability".equals(failure.getActivityType())) return false;
        if (failure.getCause() instanceof TimeoutFailure timeout)
            return timeout.getTimeoutType() == TimeoutType.TIMEOUT_TYPE_HEARTBEAT
                    || timeout.getTimeoutType() == TimeoutType.TIMEOUT_TYPE_START_TO_CLOSE;
        return failure.getCause() instanceof ApplicationFailure app && !app.isNonRetryable()
                && !IllegalArgumentException.class.getName().equals(app.getType());
    }
}
