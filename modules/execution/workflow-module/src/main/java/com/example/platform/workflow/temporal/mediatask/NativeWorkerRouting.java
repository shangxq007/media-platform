package com.example.platform.workflow.temporal.mediatask;

import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.TimeoutFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;

/** Only selection and stale/busy placement repeat here; native execution retains its activity retry contract. */
final class NativeWorkerRouting {
    private NativeWorkerRouting() {}
    // Only an explicit pre-admission refusal allows a legacy delivery to reselect.
    static <T> T dispatch(int version, Supplier<T> legacy, Supplier<T> routed) {
        if (version == Workflow.DEFAULT_VERSION) {
            try {
                return legacy.get();
            } catch (ActivityFailure failure) {
                if (!(failure.getCause() instanceof ApplicationFailure app)
                        || !app.isNonRetryable() || !"NATIVE_ROUTE_CHANGED".equals(app.getType())
                        || !"MISSING_SELECTION".equals(app.getOriginalMessage())
                        || io.temporal.workflow.CancellationScope.current().isCancelRequested()
                        || Workflow.getVersion("reselect-missing-process-v1", Workflow.DEFAULT_VERSION, 1) != 1)
                    throw failure;
            }
        }
        return routed.get();
    }

    static <T> T run(Supplier<NativeWorkerRoute> select, Function<String,T> execute) {
        String last="NO_ENROLLED_NODE";
        for(int attempt=0;attempt<90;attempt++) {
            var route=select.get();last=route.reason();
            if(route.selectedIncarnationId()==null && !"ALREADY_COMMITTED".equals(last)){
                if(!"BUSY".equals(last))throw ApplicationFailure.newNonRetryableFailure(last,"NATIVE_NO_ELIGIBLE_WORKER");
            }else{
                try{return execute.apply(route.selectedIncarnationId());}
                catch(ActivityFailure failure) {
                    Throwable cause=failure.getCause();
                    if(cause instanceof ApplicationFailure application && "NATIVE_ROUTE_CHANGED".equals(application.getType()))
                        last=application.getOriginalMessage();
                    else if(cause instanceof TimeoutFailure timeout && timeout.getTimeoutType()==io.temporal.api.enums.v1.TimeoutType.TIMEOUT_TYPE_SCHEDULE_TO_START)
                        last="QUEUE_EXPIRED";
                    else throw failure;
                }
            }
            Workflow.sleep(Duration.ofSeconds(2));
        }
        throw ApplicationFailure.newNonRetryableFailure(last,"NATIVE_PLACEMENT_WAIT_EXHAUSTED");
    }
    /** Project-visible eligibility reason. Internal queue, provider and device identity stay private. */
    static String failureCode(Throwable failure) {
        if (!(failure instanceof ApplicationFailure app)) return null;
        return switch (app.getType()) {
            case "NATIVE_PLACEMENT_WAIT_EXHAUSTED" -> "CAPACITY_WAIT_EXPIRED";
            case "NATIVE_NO_ELIGIBLE_WORKER" -> "NO_ELIGIBLE_EXECUTION_CAPACITY";
            default -> null;
        };
    }
    static ActivityOptions onMediaQueue(ActivityOptions options) {
        return options.toBuilder().setTaskQueue(com.example.platform.workflow.temporal.RenderTaskQueue.NAME).setScheduleToStartTimeout(Duration.ofSeconds(10)).build();
    }
}

