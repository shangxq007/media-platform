package com.example.platform.workflow.temporal;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/** Only these two process projections execute on the bounded shot-delivery worker. */
@ActivityInterface
public interface ShotResultActivities {
    @ActivityMethod void stepCompleted(String runId, String stepId, String result);
    @ActivityMethod String terminal(String runId, String status, String failureCode, String failedStep);
}
