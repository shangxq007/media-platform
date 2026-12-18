package com.example.platform.workflow.temporal.mediatask;

import io.temporal.api.enums.v1.RetryState;
import io.temporal.api.enums.v1.TimeoutType;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.TimeoutFailure;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CapabilityExecutionRetryTest {
    private boolean retries(String activity, Throwable cause) {
        return CapabilityExecutionWorkflowImpl.retryExecution(new ActivityFailure(
                "delivery failed", 1, 2, activity, "id",
                RetryState.RETRY_STATE_MAXIMUM_ATTEMPTS_REACHED, "worker", cause));
    }

    @Test void onlyRerouteRetryableExecutionLoss() {
        var heartbeat = new TimeoutFailure("lost", null, TimeoutType.TIMEOUT_TYPE_HEARTBEAT);
        assertTrue(retries("ExecuteCapability", heartbeat));
        assertFalse(retries("LocateCapability", heartbeat));
        assertFalse(retries("ExecuteCapability",
                new TimeoutFailure("placement", null, TimeoutType.TIMEOUT_TYPE_SCHEDULE_TO_START)));
        assertTrue(retries("ExecuteCapability", ApplicationFailure.newFailure("io", "IO")));
        assertFalse(retries("ExecuteCapability", ApplicationFailure.newNonRetryableFailure("blocked", "REFUSED")));
        assertFalse(retries("ExecuteCapability", ApplicationFailure.newFailure("invalid", IllegalArgumentException.class.getName())));
    }
}
