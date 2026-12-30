package com.example.platform.render.integration.extension;

import com.example.platform.extension.api.port.ProcessToolRunner;
import com.example.platform.extension.api.port.ToolCatalog;
import com.example.platform.extension.api.port.ToolRunner;
import com.example.platform.extension.domain.ToolDefinition;
import com.example.platform.extension.domain.ToolExecutionRequest;
import com.example.platform.extension.domain.ToolExecutionResult;
import com.example.platform.extension.domain.ToolExecutionSafetyPolicy;
import com.example.platform.extension.domain.ToolRunRequest;
import com.example.platform.extension.domain.ToolRunResult;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.SandboxExecutionResult;
import com.example.platform.sandbox.SandboxFailureCode;
import com.example.platform.sandbox.SandboxProcessExecutionPort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Composition adapter from extension-owned tool ports to the canonical sandbox process port. */
@Component
public final class ExtensionSandboxToolRunnerAdapter implements ProcessToolRunner, ToolRunner {
    private static final ToolExecutionSafetyPolicy DEFAULT_POLICY = ToolExecutionSafetyPolicy.defaults();
    private static final Map<String, String> DEFAULT_ENVIRONMENT =
            Map.of("PATH", "/usr/bin:/bin", "LANG", "C");

    private final ToolCatalog toolRegistry;
    private final SandboxProcessExecutionPort sandbox;

    public ExtensionSandboxToolRunnerAdapter(
            ToolCatalog toolRegistry, SandboxProcessExecutionPort sandbox) {
        this.toolRegistry = toolRegistry;
        this.sandbox = sandbox;
    }

    @Override
    public ToolExecutionResult execute(ToolExecutionRequest request) {
        return execute(request, DEFAULT_POLICY);
    }

    @Override
    public ToolExecutionResult execute(
            ToolExecutionRequest request, ToolExecutionSafetyPolicy policy) {
        Instant started = Instant.now();
        var result = dispatch(registeredTool(request.toolKey()), request, policy);
        Instant ended = Instant.now();
        boolean timedOut = result.failure().map(f -> f.code() == SandboxFailureCode.PROCESS_TIMEOUT)
                .orElse(false);
        return new ToolExecutionResult(exitCode(result), result.stdout().utf8(), errorOutput(result), timedOut,
                started, ended, Duration.between(started, ended),
                result.stdout().truncated() || result.stderr().truncated());
    }

    private ToolDefinition registeredTool(String key) {
        return toolRegistry.findTool(key).orElseThrow(() -> new IllegalArgumentException("Unknown tool"));
    }

    private SandboxExecutionResult dispatch(ToolDefinition tool, ToolExecutionRequest request,
                                            ToolExecutionSafetyPolicy policy) {
        String executable = tool.executable();
        requireAllowedExecutable(executable);
        var registered = tool.executionSafetyPolicy() == null ? DEFAULT_POLICY : tool.executionSafetyPolicy();
        var supplied = policy == null ? DEFAULT_POLICY : policy;
        Path workspace = requireWorkspace(request.workingDirectory() != null
                ? request.workingDirectory() : supplied.workingDirectory());
        checkPolicy(registered, workspace);
        checkPolicy(supplied, workspace);
        long timeoutMillis = Math.min(registered.timeoutMillis(), supplied.timeoutMillis());
        if (request.timeoutMillis() > 0) timeoutMillis = Math.min(timeoutMillis, request.timeoutMillis());
        long captureBytes = Math.min(registered.maxOutputBytes(), supplied.maxOutputBytes());
        List<String> command = command(executable, request.args());
        Map<String, String> environment = new LinkedHashMap<>(request.environment());
        DEFAULT_ENVIRONMENT.forEach(environment::putIfAbsent);
        return executeSandbox(command, workspace, environment, timeoutMillis, captureBytes);
    }

    private static int exitCode(SandboxExecutionResult result) {
        int code = result.exitCode().orElse(-1);
        boolean failed = result.failure().isPresent() || !result.observation().cleanup().completed();
        return failed && code == 0 ? -1 : code;
    }

    @Override
    public ToolRunResult run(ToolRunRequest request) {
        var tool = registeredTool(request.toolKey());
        if (!tool.executable().equals(request.executable()) || request.timeoutMillis() <= 0) {
            throw new IllegalArgumentException("Invalid tool binding or timeout");
        }
        try {
            Path workspace = Files.createTempDirectory("cli-recipe-");
            try {
                var call = new ToolExecutionRequest(tool.key(), request.args(), Map.of(),
                        workspace.toString(), request.timeoutMillis());
                var result = dispatch(tool, call, DEFAULT_POLICY);
                return new ToolRunResult(exitCode(result), result.stdout().utf8(), errorOutput(result));
            } finally {
                // Recipes declare no file output. Never traverse or delete unexpected files.
                Files.deleteIfExists(workspace.resolve(".sandbox-output"));
                Files.deleteIfExists(workspace.resolve(".sandbox-tmp"));
                Files.delete(workspace);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Tool workspace preparation or cleanup failed", failure);
        }
    }

    private SandboxExecutionResult executeSandbox(
            List<String> command,
            Path workspace,
            Map<String, String> environment,
            long timeoutMillis,
            long captureBytes) {
        try {
            return sandbox.execute(
                    command,
                    workspace,
                    workspace,
                    Set.of(),
                    environment,
                    Duration.ofMillis(timeoutMillis),
                    captureBytes,
                    SandboxCancellation.never());
        } catch (IOException failure) {
            throw new IllegalStateException("sandbox process execution failed", failure);
        }
    }

    private void requireAllowedExecutable(String executable) {
        if (!toolRegistry.isAllowedExecutable(executable)) {
            throw new IllegalArgumentException("Executable not in allowlist");
        }
    }

    private static void checkPolicy(ToolExecutionSafetyPolicy policy, Path workspace) {
        if (policy.networkAccess() || !policy.allowedOutputPaths().isEmpty()) {
            throw new IllegalArgumentException("unsupported network or output path policy");
        }
        if (policy.workingDirectory() != null && !requireWorkspace(policy.workingDirectory()).equals(workspace)) {
            throw new IllegalArgumentException("working directory differs from tool policy");
        }
    }

    private static Path requireWorkspace(String requestedWorkingDirectory) {
        if (requestedWorkingDirectory == null || requestedWorkingDirectory.isBlank()) {
            throw new IllegalArgumentException("explicit bounded working directory is required");
        }
        Path workspace = Path.of(requestedWorkingDirectory).toAbsolutePath().normalize();
        if (!Files.isDirectory(workspace)) {
            throw new IllegalArgumentException("working directory does not exist: " + workspace);
        }
        return workspace;
    }

    private static List<String> command(String executable, List<String> arguments) {
        List<String> command = new ArrayList<>();
        command.add(executable);
        if (arguments != null) {
            command.addAll(arguments);
        }
        return command;
    }

    private static String errorOutput(SandboxExecutionResult result) {
        String primary = result.failure().map(failure -> failure.code() + ": " + failure.message())
                .orElseGet(() -> result.stderr().utf8());
        if (result.observation().cleanup().completed()
                || result.failure().map(f -> f.code() == SandboxFailureCode.SANDBOX_CLEANUP_FAILED).orElse(false)) {
            return primary;
        }
        return primary + " [SANDBOX_CLEANUP_FAILED]";
    }
}
