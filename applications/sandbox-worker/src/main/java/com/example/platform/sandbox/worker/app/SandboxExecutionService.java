package com.example.platform.sandbox.worker.app;

import com.example.platform.sandbox.worker.config.SandboxWorkerProperties;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.SandboxProcessExecutionPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Stages bounded Python input for the isolated process port and checks cleanup before returning. */
@Service
public class SandboxExecutionService {

    private static final Logger log = LoggerFactory.getLogger(SandboxExecutionService.class);

    private final SandboxWorkerProperties properties;
    private final SandboxProcessExecutionPort processExecution;

    public SandboxExecutionService(
            SandboxWorkerProperties properties, SandboxProcessExecutionPort processExecution) {
        this.properties = properties;
        this.processExecution = processExecution;
    }

    /**
     * Execute code in an isolated subprocess.
     *
     * @param language  the programming language (e.g., "python")
     * @param code      the source code to execute
     * @param timeoutMs maximum wall-clock time in milliseconds
     * @return the execution result
     */
    public SandboxExecutionResult execute(String language, String code, long timeoutMs) {
        // Validate inputs
        if (language == null || language.isBlank()) {
            return SandboxExecutionResult.denied("Language must be specified");
        }
        if (code == null || code.isBlank()) {
            return SandboxExecutionResult.denied("Code must not be blank");
        }
        byte[] source = code.getBytes(StandardCharsets.UTF_8);
        if (source.length > properties.maxCodeBytes()) {
            return SandboxExecutionResult.denied(
                    "Code exceeds maximum size of " + properties.maxCodeBytes() + " bytes");
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        if (!(normalized.equals("python") || normalized.equals("py"))
                || properties.allowedLanguages().stream().noneMatch(normalized::equalsIgnoreCase)) {
            return SandboxExecutionResult.denied("Language is not supported");
        }

        long effectiveTimeoutMs = Math.min(
                Math.max(timeoutMs, 100),
                properties.maxExecutionSeconds() * 1000L);

        try {
            return executeInSubprocess(source, effectiveTimeoutMs);
        } catch (IOException | UncheckedIOException failure) {
            return SandboxExecutionResult.error("Sandbox I/O or cleanup failed");
        }
    }

    private SandboxExecutionResult executeInSubprocess(byte[] source, long timeoutMs) throws IOException {
        Path workspace = Files.createTempDirectory("sandbox-");
        boolean safeToRemove = true;
        try {
            Path script = Files.write(workspace.resolve("main.py"), source, StandardOpenOption.CREATE_NEW);
            safeToRemove = false;
            var process = processExecution.execute(
                    List.of("python3", script.toString()), workspace, workspace, Set.of(script),
                    Map.of("PATH", "/usr/bin:/bin", "HOME", workspace.toString(), "LANG", "C.UTF-8",
                            "PYTHONUNBUFFERED", "1", "PYTHONDONTWRITEBYTECODE", "1"),
                    Duration.ofMillis(timeoutMs), properties.maxOutputBytes(), SandboxCancellation.never());
            var observation = process.observation();
            safeToRemove = observation != null && observation.cleanup() != null
                    && observation.cleanup().completed();
            if (!safeToRemove) {
                return SandboxExecutionResult.error("Sandbox cleanup unconfirmed");
            }
            return SandboxExecutionResult.from(process, timeoutMs);
        } finally {
            if (safeToRemove) {
                try (var paths = Files.walk(workspace)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            } else {
                log.warn("Sandbox process cleanup unconfirmed, preserving its workspace");
            }
        }
    }
}
