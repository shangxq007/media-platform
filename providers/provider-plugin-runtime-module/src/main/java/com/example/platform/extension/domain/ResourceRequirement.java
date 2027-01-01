package com.example.platform.extension.domain;

/**
 * Resource requirement declaration (frozen contract
 * PLUGIN_CAPABILITY_REGISTRY_V1_CONTRACT_V1).
 *
 * Resource bounds are declarations validated at registration. The execution host enforces limits.
 *
 * @param maxConcurrency       required declared concurrency bound
 * @param maxMemoryMb          declared bound
 * @param maxCpuPercent        declared bound
 * @param maxQueueSize         required declared queue bound
 * @param maxInputBytes        declared bound
 * @param maxOutputBytes       declared bound
 * @param timeoutMs            declared bound
 * @param gpu                  required GPU availability declaration
 * @param temporaryDiskMb      declared temporary-disk bound
 * @param networkAllowed       declared network flag
 * @param executionDurationMs  declared execution duration (&lt;= timeoutMs)
 */
public record ResourceRequirement(
        int maxConcurrency,
        int maxMemoryMb,
        int maxCpuPercent,
        int maxQueueSize,
        long maxInputBytes,
        long maxOutputBytes,
        long timeoutMs,
        boolean gpu,
        int temporaryDiskMb,
        boolean networkAllowed,
        long executionDurationMs) {

    /** Platform maximum timeout accepted by P1 validation (120s). */
    public static final long PLATFORM_MAX_TIMEOUT_MS = 120_000L;

    /**
     * Numeric bound validation (frozen A045): all numeric bounds &gt;= 0;
     * timeout within platform max (120s); execution duration &lt;= timeout.
     */
    public boolean boundsValid() {
        if (maxConcurrency < 0 || maxMemoryMb < 0 || maxCpuPercent < 0 || maxQueueSize < 0) {
            return false;
        }
        if (maxInputBytes < 0 || maxOutputBytes < 0) {
            return false;
        }
        if (timeoutMs <= 0 || timeoutMs > PLATFORM_MAX_TIMEOUT_MS) {
            return false;
        }
        if (temporaryDiskMb < 0) {
            return false;
        }
        return executionDurationMs >= 0 && executionDurationMs <= timeoutMs;
    }
}
