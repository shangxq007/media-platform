package com.example.platform.workflow.temporal.mediatask;

/** The historic wire field "queue" identifies a selected process, never a poll destination. */
public record NativeWorkerRoute(String queue, String reason) {
    public String selectedIncarnationId() { return queue; }
}

