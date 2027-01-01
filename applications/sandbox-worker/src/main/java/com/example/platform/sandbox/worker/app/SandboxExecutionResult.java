package com.example.platform.sandbox.worker.app;

import com.example.platform.sandbox.SandboxFailureCode;

/**
 * Result of a sandbox code execution.
 */
public record SandboxExecutionResult(
    Status status,
    String stdout,
    String stderr,
    int exitCode,
    long durationMs,
    boolean truncated,
    String errorCode,
    String message
) {
    public enum Status {
        SUCCESS,
        FAILED,
        TIMEOUT,
        DENIED,
        ERROR
    }

    static SandboxExecutionResult from(com.example.platform.sandbox.SandboxExecutionResult process, long timeoutMs) {
        var elapsed = process.observation().elapsed();
        if (elapsed == null || elapsed.isNegative()) return error("Missing execution duration");
        long duration = elapsed.toMillis();
        int exit = process.exitCode().orElse(-1);
        boolean truncated = process.stdout().truncated() || process.stderr().truncated();
        var failure = process.failure().orElse(null);
        if (failure != null && failure.code() == SandboxFailureCode.PROCESS_TIMEOUT) {
            return new SandboxExecutionResult(Status.TIMEOUT, "", "", -1, duration, truncated,
                    "TIMEOUT", "Execution timed out after " + timeoutMs + "ms");
        }
        if (failure != null && failure.code() != SandboxFailureCode.PROCESS_CRASHED) {
            return new SandboxExecutionResult(Status.ERROR, "", "", -1, duration, truncated,
                    "ERROR", failure.code().name());
        }
        if (failure == null && process.exitCode().isEmpty()) return error("Missing process exit status");
        if (failure != null || exit != 0) {
            return new SandboxExecutionResult(Status.FAILED, "", process.stderr().utf8(), exit,
                    duration, truncated, "", "");
        }
        return new SandboxExecutionResult(Status.SUCCESS, process.stdout().utf8(), "", 0,
                duration, truncated, "", "");
    }

    public static SandboxExecutionResult denied(String message) {
        return new SandboxExecutionResult(Status.DENIED, "", "", -1, 0, false, "DENIED", message);
    }

    public static SandboxExecutionResult error(String message) {
        return new SandboxExecutionResult(Status.ERROR, "", "", -1, 0, false, "ERROR", message);
    }
}
