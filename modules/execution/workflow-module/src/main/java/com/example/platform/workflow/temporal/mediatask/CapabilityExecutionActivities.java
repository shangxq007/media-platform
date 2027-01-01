package com.example.platform.workflow.temporal.mediatask;

import io.temporal.activity.ActivityInterface;

/** Generic Artifact-sourced execution adapter; lifecycle and publication remain Execution-owned. */
@ActivityInterface
public interface CapabilityExecutionActivities {
    NativeWorkerRoute locateCapability(String tenant,String project,String execution,long generation);

    void executeCapability(String tenantId,String projectId,String executionId,long generation,String selectedIncarnationId);
    void failCapability(String tenantId,String projectId,String executionId,long generation,boolean cancelled,String failureCode);
}
