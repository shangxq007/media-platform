package com.example.platform.workflow.temporal.mediatask;

/** A private Temporal activity destination for a freshly matched process. */
public record NativeWorkerRoute(String queue,String reason) {}

