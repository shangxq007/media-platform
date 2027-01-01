package com.example.platform.sandbox.worker.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Configuration properties for the sandbox worker.
 */
@ConfigurationProperties(prefix = "sandbox.worker")
public record SandboxWorkerProperties(
    int maxExecutionSeconds,
    int maxOutputBytes,
    int maxCodeBytes,
    List<String> allowedLanguages
) {
    public SandboxWorkerProperties {
        if (maxExecutionSeconds <= 0) maxExecutionSeconds = 5;
        if (maxExecutionSeconds > 120) maxExecutionSeconds = 120;
        if (maxOutputBytes <= 0) maxOutputBytes = 1024 * 1024;
        if (maxCodeBytes <= 0) maxCodeBytes = 65536;
        // An explicit empty allow-list must deny all requests.
        allowedLanguages = allowedLanguages == null ? List.of("python", "py") : List.copyOf(allowedLanguages);
    }
}
