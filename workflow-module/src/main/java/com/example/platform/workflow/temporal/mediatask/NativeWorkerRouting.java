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
    static <T> T run(Supplier<NativeWorkerRoute> select, Function<String,T> execute) {
        String last="NO_ENROLLED_NODE";
        for(int attempt=0;attempt<90;attempt++) {
            var route=select.get();last=route.reason();
            if(route.queue()==null){
                if(!"BUSY".equals(last))throw ApplicationFailure.newNonRetryableFailure(last,"NATIVE_NO_ELIGIBLE_WORKER");
            }else{
                try{return execute.apply(route.queue());}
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
    static ActivityOptions on(String queue,ActivityOptions options) {
        return options.toBuilder().setTaskQueue(queue).setScheduleToStartTimeout(Duration.ofSeconds(10)).build();
    }
}

