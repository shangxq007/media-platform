package com.example.platform.sandbox.worker.app;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.sandbox.worker.config.SandboxWorkerConfig;
import com.example.platform.sandbox.worker.config.SandboxWorkerProperties;
import com.example.platform.sandbox.BoundedCapture;
import com.example.platform.sandbox.SandboxCleanupObservation;
import com.example.platform.sandbox.SandboxExecutionHandle;
import com.example.platform.sandbox.SandboxExecutionObservation;
import com.example.platform.sandbox.SandboxFailure;
import com.example.platform.sandbox.SandboxFailureCode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SandboxExecutionServiceTest {

    private SandboxExecutionService executionService;

    @BeforeEach
    void setUp() {
        SandboxWorkerProperties props = new SandboxWorkerProperties(
                5, 1024 * 1024, 65536, List.of("python", "py"));
        executionService = new SandboxExecutionService(props,
                (command, workspace, workingDirectory, readOnlyInputs, exactEnvironment,
                        timeout, captureBytes, cancellation) -> fakeExecution(
                                Files.readString(Path.of(command.get(1))), workingDirectory,
                                captureBytes));
    }

    @Test
    void pythonHelloWorldReturnsSuccess() {
        SandboxExecutionResult result = executionService.execute(
                "python", "print('hello world')", 5000);

        assertEquals(SandboxExecutionResult.Status.SUCCESS, result.status());
        assertTrue(result.stdout().contains("hello world"));
        assertEquals(0, result.exitCode());
    }

    @Test
    void pythonWithInputOutput() {
        SandboxExecutionResult result = executionService.execute(
                "python", "import sys; print(sys.version)", 5000);

        assertEquals(SandboxExecutionResult.Status.SUCCESS, result.status());
        assertFalse(result.stdout().isBlank());
    }

    @Test
    void pythonSyntaxErrorReturnsFailed() {
        SandboxExecutionResult result = executionService.execute(
                "python", "def foo(\n  pass", 5000);

        assertEquals(SandboxExecutionResult.Status.FAILED, result.status());
        assertNotEquals(0, result.exitCode());
    }

    @Test
    void pythonInfiniteLoopReturnsTimeout() {
        SandboxExecutionResult result = executionService.execute(
                "python", "while True: pass", 500);

        assertEquals(SandboxExecutionResult.Status.TIMEOUT, result.status());
    }

    @Test
    void unsupportedLanguageReturnsDenied() {
        SandboxExecutionResult result = executionService.execute(
                "rust", "fn main() {}", 5000);

        assertEquals(SandboxExecutionResult.Status.DENIED, result.status());
        assertTrue(result.message().contains("not supported"));
    }

    @Test
    void blankCodeReturnsDenied() {
        SandboxExecutionResult result = executionService.execute("python", "", 5000);

        assertEquals(SandboxExecutionResult.Status.DENIED, result.status());
    }

    @Test
    void nullLanguageReturnsDenied() {
        SandboxExecutionResult result = executionService.execute(null, "code", 5000);

        assertEquals(SandboxExecutionResult.Status.DENIED, result.status());
    }

    @Test
    void outputTruncatedWhenTooLong() {
        // Generate very large output
        SandboxExecutionResult result = executionService.execute(
                "python", "print('x' * 2000000)", 10000);

        assertEquals(SandboxExecutionResult.Status.SUCCESS, result.status());
        assertTrue(result.truncated());
        assertEquals(1024 * 1024, result.stdout().getBytes(StandardCharsets.UTF_8).length);
    }

    private final ApplicationContextRunner worker = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(SandboxWorkerConfig.class);

    @Test
    void workerResourceBindsTheLanguageList() {
        worker.run(context -> {
            var env = context.getEnvironment();
            assertEquals("sandbox-worker", env.getProperty("spring.application.name"));
            assertEquals("python", env.getProperty("sandbox.worker.allowed-languages[0]"));
            assertEquals("py", env.getProperty("sandbox.worker.allowed-languages[1]"));
            assertEquals(List.of("python", "py"), context.getBean(SandboxWorkerProperties.class).allowedLanguages());
        });
    }

    @Test
    void restrictedAndEmptyListsDenyRequestsBeforeProcessCreation() {
        worker.withPropertyValues("sandbox.worker.allowed-languages=python").run(context -> {
            var properties = context.getBean(SandboxWorkerProperties.class);
            assertEquals(List.of("python"), properties.allowedLanguages());
            assertDenied(properties, "PY");
        });
        worker.withPropertyValues("sandbox.worker.allowed-languages=").run(context -> {
            var properties = context.getBean(SandboxWorkerProperties.class);
            assertTrue(properties.allowedLanguages().isEmpty());
            assertDenied(properties, "python");
            assertDenied(properties, "py");
        });
    }

    private static void assertDenied(SandboxWorkerProperties properties, String language) {
        var service = new SandboxExecutionService(properties, (cmd, ws, dir, ro, env, timeout, cap, cancel) ->
                fail("Denied input must never reach a process"));
        assertEquals(SandboxExecutionResult.Status.DENIED, service.execute(language, "pass", 500).status());
    }

    @Test
    void allowListCannotInventAnInterpreterOrChangeAfterBinding() {
        var input = new java.util.ArrayList<>(List.of("python", "other"));
        var props = new SandboxWorkerProperties(3, 64, 4, input);
        input.add("py");
        var service = new SandboxExecutionService(props, (cmd, ws, dir, ro, env, timeout, cap, cancel) ->
                fail("Denied input must never reach a process"));
        assertEquals(SandboxExecutionResult.Status.DENIED, service.execute("other", "pass", 500).status());
        assertEquals(SandboxExecutionResult.Status.DENIED, service.execute("py", "pass", 500).status());
        assertEquals(SandboxExecutionResult.Status.DENIED, service.execute("python", "中文", 500).status());
    }

    @Test
    void failedProcessReportsStderrTruncationAndActualElapsedTime() {
        var props = new SandboxWorkerProperties(3, 4, 64, List.of("python"));
        var workspace = new java.util.concurrent.atomic.AtomicReference<Path>();
        var service = new SandboxExecutionService(props, (cmd, ws, dir, ro, env, timeout, cap, cancel) -> {
            workspace.set(ws);
            assertEquals(Duration.ofSeconds(3), timeout);
            assertEquals(4, cap);
            assertEquals("python3", cmd.getFirst());
            assertEquals(Set.of(ws.resolve("main.py")), ro);
            return new com.example.platform.sandbox.SandboxExecutionResult(OptionalInt.of(2),
                    new BoundedCapture(new byte[0], false),
                    new BoundedCapture("fail".getBytes(StandardCharsets.UTF_8), true),
                    Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_CRASHED, "crashed", Set.of())),
                    new SandboxExecutionObservation(new SandboxExecutionHandle(42, Instant.now()),
                            dir, Duration.ofMillis(213), SandboxCleanupObservation.succeeded(0, List.of())));
        });
        var result = service.execute("PYTHON", "pass", 10_000);
        assertEquals(SandboxExecutionResult.Status.FAILED, result.status());
        assertEquals(2, result.exitCode());
        assertEquals(213, result.durationMs());
        assertEquals("fail", result.stderr());
        assertTrue(result.truncated());
        assertFalse(Files.exists(workspace.get()));
    }

    @Test
    void unconfirmedCleanupRejectsSuccessAndPreservesTheInput() throws Exception {
        var props = new SandboxWorkerProperties(3, 64, 64, List.of("python"));
        var staged = new java.util.concurrent.atomic.AtomicReference<Path>();
        var service = new SandboxExecutionService(props, (cmd, ws, dir, ro, env, timeout, cap, cancel) -> {
            staged.set(Path.of(cmd.get(1)));
            return new com.example.platform.sandbox.SandboxExecutionResult(OptionalInt.of(0),
                    new BoundedCapture(new byte[]{1}, false), new BoundedCapture(new byte[0], false),
                    Optional.empty(), new SandboxExecutionObservation(new SandboxExecutionHandle(42, Instant.now()),
                            dir, Duration.ZERO, SandboxCleanupObservation.failed(1, List.of(42L), "unconfirmed")));
        });
        try {
            var result = service.execute("python", "pass", 500);
            assertEquals(SandboxExecutionResult.Status.ERROR, result.status());
            assertEquals("", result.stdout());
            assertEquals("pass", Files.readString(staged.get()));
        } finally {
            // This test port did not launch a process.
            if (staged.get() != null) {
                Files.deleteIfExists(staged.get());
                Files.deleteIfExists(staged.get().getParent());
            }
        }
    }

    @Test
    void pyLanguageAliasWorks() {
        SandboxExecutionResult result = executionService.execute(
                "py", "print('hello')", 5000);

        assertEquals(SandboxExecutionResult.Status.SUCCESS, result.status());
    }

    private com.example.platform.sandbox.SandboxExecutionResult fakeExecution(
            String code, Path workingDirectory, long captureBytes) {
        if (code.contains("while True")) {
            return result(OptionalInt.empty(), "", "",
                    Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_TIMEOUT,
                            "process exceeded wall-clock timeout", Set.of())), false,
                    workingDirectory);
        }
        if (code.contains("def foo(")) {
            return result(OptionalInt.of(1), "", "syntax error",
                    Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_CRASHED,
                            "process exited non-zero", Set.of())), false, workingDirectory);
        }
        String stdout = code.contains("sys.version") ? "3.13-test\n"
                : code.contains("2000000") ? "x".repeat(Math.toIntExact(captureBytes))
                : code.contains("hello world") ? "hello world\n" : "hello\n";
        return result(OptionalInt.of(0), stdout, "", Optional.empty(),
                code.contains("2000000"), workingDirectory);
    }

    private com.example.platform.sandbox.SandboxExecutionResult result(
            OptionalInt exitCode,
            String stdout,
            String stderr,
            Optional<SandboxFailure> failure,
            boolean truncated,
            Path workingDirectory) {
        Instant now = Instant.now();
        return new com.example.platform.sandbox.SandboxExecutionResult(exitCode,
                new BoundedCapture(stdout.getBytes(StandardCharsets.UTF_8), truncated),
                new BoundedCapture(stderr.getBytes(StandardCharsets.UTF_8), false), failure,
                new SandboxExecutionObservation(new SandboxExecutionHandle(42, now),
                        workingDirectory, Duration.ZERO,
                        new SandboxCleanupObservation(true, 0, List.of(), "")));
    }
}
