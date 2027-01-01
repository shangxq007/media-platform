package com.example.platform.workerfabric.domain.providernative;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.sandbox.BoundedCapture;
import com.example.platform.sandbox.BoundedProcessLauncher;
import com.example.platform.sandbox.EffectiveSandboxExecutionSpecification;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.SandboxCleanupObservation;
import com.example.platform.sandbox.SandboxExecutionHandle;
import com.example.platform.sandbox.SandboxExecutionObservation;
import com.example.platform.sandbox.SandboxExecutionRequirement;
import com.example.platform.sandbox.ProcessRequirement;
import com.example.platform.sandbox.SandboxExecutionResult;
import com.example.platform.sandbox.SandboxFailure;
import com.example.platform.sandbox.SandboxFailureCode;
import com.example.platform.sandbox.SandboxResolution;
import com.example.platform.sandbox.SandboxRuntimeCapabilities;
import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.workerfabric.domain.ExecutionAttemptId;
import com.example.platform.workerfabric.reuse.MaterializedExecutionInput;
import com.example.platform.workerfabric.domain.ExecutionOwnershipGeneration;
import com.example.platform.workerfabric.domain.SandboxRuntimeAvailability;
import com.example.platform.workerfabric.domain.SandboxRuntimeRequirement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SandboxRuntimeCommandExecutorTest {

    private static final String UNRELATED_SECRET_ENVIRONMENT_FIXTURE =
            "D1_SECRET_FIXTURE_MUST_NOT_LEAK";

    @Test
    void worker_eligibility_and_neutral_capability_evidence_must_agree() {
        SandboxResolution resolution = WorkerSandboxEligibilityResolver.resolve(
                SandboxRuntimeRequirement.REQUIRED,
                SandboxRuntimeAvailability.AVAILABLE,
                mock(SandboxExecutionRequirement.class),
                SandboxRuntimeCapabilities.unavailable("probe-failed"));

        assertThat(resolution).isEqualTo(new SandboxResolution.Rejected(SandboxFailure.of(
                SandboxFailureCode.SANDBOX_UNAVAILABLE,
                "coarse sandbox availability disagrees with capability evidence",
                Set.of())));
    }

    @Test
    void exit_zero_without_candidate_bytes_cannot_reach_output_staging_or_completion() {
        BoundedProcessLauncher launcher = (specification, cancellation) -> result(
                OptionalInt.of(0), new byte[0], Optional.empty());
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(), SandboxCancellation.never());

        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class, failure ->
                        assertThat(failure.code())
                                .isEqualTo(ProviderNativeFailureCode.EMPTY_PROVIDER_OUTPUT));
    }

    @Test
    void cleanup_failure_is_observable_and_cannot_become_provider_output() {
        SandboxFailure cleanup = SandboxFailure.of(
                SandboxFailureCode.SANDBOX_CLEANUP_FAILED, "survivor", Set.of());
        BoundedProcessLauncher launcher = (specification, cancellation) -> result(
                OptionalInt.of(0), "candidate".getBytes(), Optional.of(cleanup));
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(), SandboxCancellation.never());

        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(ProviderNativeFailureCode.PROCESS_CLEANUP_FAILED));
    }

    @org.junit.jupiter.api.io.TempDir Path root;

    @Test
    void cancelledCommandsDoNotPrepareOrLaunchAndCancellationDuringPreparationClosesInputs() throws Exception {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean(true);
        var prepared = new java.util.concurrent.atomic.AtomicInteger();
        var closed = new java.util.concurrent.atomic.AtomicInteger();
        var output = java.nio.file.Files.writeString(root.resolve(ProviderNativeOutputFiles.RENDER_OUTPUT), "preserve");
        SandboxExecutionPolicyResolver policy = new SandboxExecutionPolicyResolver() {
            @Override public SandboxResolution resolve(ExecutionCommand command, List<MaterializedExecutionInput> inputs) {
                return resolved();
            }
            @Override public PreparedResolution prepare(ExecutionCommand command, List<MaterializedExecutionInput> inputs) {
                prepared.incrementAndGet();
                cancelled.set(true);
                return new PreparedResolution(resolve(command, inputs), closed::incrementAndGet);
            }
        };
        var executor = new SandboxRuntimeCommandExecutor((spec, token) -> {
            throw new AssertionError("cancelled command launched");
        }, policy, cancelled::get, root);
        for (int count = 0; count <= 1; count++) {
            cancelled.set(count == 0);
            assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                    .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo(ProviderNativeFailureCode.PROCESS_CANCELLED));
            assertThat(prepared.get()).isEqualTo(count);
            assertThat(closed.get()).isEqualTo(count);
            assertThat(output).hasContent("preserve");
        }
    }

    @Test
    void cancellationCannotHideAnActuallySurvivingChildOrRemoveItsInput() throws Exception {
        var input=java.nio.file.Files.writeString(root.resolve("input"),"owned-media-bytes");
        var marker=root.resolve("consumed");var unrelated=java.nio.file.Files.writeString(root.resolve("not-owned"),"keep");
        var builder=new ProcessBuilder("/usr/bin/python3","-c",
                "from pathlib import Path; import sys,time; Path(sys.argv[2]).write_bytes(Path(sys.argv[1]).read_bytes()); time.sleep(15)",input.toString(),marker.toString());
        builder.environment().clear();builder.environment().put("PATH","/usr/bin:/bin");
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process child=builder.start();var born=child.info().startInstant().orElseThrow();
        try {
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while(!java.nio.file.Files.exists(marker) && child.isAlive() && System.nanoTime()<deadline)Thread.sleep(10);
            assertThat(java.nio.file.Files.readString(marker)).isEqualTo("owned-media-bytes");
            var cancel = new java.util.concurrent.atomic.AtomicBoolean();
            BoundedProcessLauncher launcher=(specification,cancellation)-> {
                cancel.set(true);
                assertThat(cancellation.isCancellationRequested()).isTrue();
                return new SandboxExecutionResult(OptionalInt.empty(),new BoundedCapture(new byte[0],false),new BoundedCapture(new byte[0],false),
                        Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_TERMINATED_BY_LIMIT,"cancellation requested",Set.of())),
                        new SandboxExecutionObservation(new SandboxExecutionHandle(child.pid(),born),root,Duration.ZERO,
                                SandboxCleanupObservation.failed(1,List.of(child.pid()),"controlled surviving child")));
            };
            var executor=new SandboxRuntimeCommandExecutor(launcher,(command,inputs)->resolved(),cancel::get);
            assertThatThrownBy(()->executor.execute(bundle(),List.of())).isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                    failure->assertThat(failure.code()).isEqualTo(ProviderNativeFailureCode.PROCESS_CLEANUP_FAILED));
            assertThat(child.isAlive()).isTrue();assertThat(child.info().startInstant()).contains(born);
            assertThat(java.nio.file.Files.readString(input)).isEqualTo("owned-media-bytes");assertThat(java.nio.file.Files.readString(unrelated)).isEqualTo("keep");
        } finally {
            if(child.isAlive())child.destroyForcibly();
            assertThat(child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(child.isAlive()).isFalse();
        }
    }

    @Test
    void truncated_stdout_cannot_become_provider_output() {
        BoundedProcessLauncher launcher = (specification, cancellation) -> result(
                OptionalInt.of(0),
                new BoundedCapture("partial-media".getBytes(), true),
                Optional.empty());
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(), SandboxCancellation.never());

        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo(
                                ProviderNativeFailureCode.PROCESS_OUTPUT_TRUNCATED));
    }

    @Test
    void frameOutputMustBeCompleteEvenWithAConfiguredDirectory() throws Exception {
        var file = ProviderNativeOutputFiles.renderOutput(root);
        java.nio.file.Files.writeString(file, "previous");
        var partial = new SandboxRuntimeCommandExecutor(
                (spec, cancel) -> result(OptionalInt.of(0), new BoundedCapture(new byte[]{1}, true), Optional.empty()),
                (command, inputs) -> resolved(), SandboxCancellation.never(), root);
        assertThatThrownBy(() -> partial.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class, error ->
                        assertThat(error.code()).isEqualTo(ProviderNativeFailureCode.PROCESS_OUTPUT_TRUNCATED));
        assertThat(file).doesNotExist();
        var complete = new SandboxRuntimeCommandExecutor(
                (spec, cancel) -> result(OptionalInt.of(0), new byte[]{1, 2}, Optional.empty()),
                (command, inputs) -> resolved(), SandboxCancellation.never(), root);
        try (var output = complete.execute(bundle(), List.of()).content()) {
            assertThat(output.readAllBytes()).containsExactly(1, 2);
        }
    }

    @Test
    void missingAndEmptyDeclaredOutputsCannotBeReplacedByDiagnostics() {
        var resolution = resolved();
        when(resolution.specification().process().arguments()).thenReturn(List.of(ProviderNativeOutputFiles.RENDER_OUTPUT));
        var file = ProviderNativeOutputFiles.renderOutput(root);
        for (boolean createEmpty : List.of(false, true)) {
            var executor = new SandboxRuntimeCommandExecutor((spec, cancel) -> {
                if (createEmpty) java.nio.file.Files.createFile(file);
                return result(OptionalInt.of(0), "diagnostic".getBytes(StandardCharsets.UTF_8), Optional.empty());
            }, (command, inputs) -> resolution, SandboxCancellation.never(), root);
            assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                    .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class, error ->
                            assertThat(error.code()).isEqualTo(ProviderNativeFailureCode.EMPTY_PROVIDER_OUTPUT));
            assertThat(file).doesNotExist();
        }
    }

    @Test
    void missingOrNonzeroExitCannotPublishAFileEvenWithoutLauncherFailure() {
        var file = ProviderNativeOutputFiles.renderOutput(root);
        for (var exit : List.of(OptionalInt.empty(), OptionalInt.of(2))) {
            var executor = new SandboxRuntimeCommandExecutor((spec, cancel) -> {
                java.nio.file.Files.writeString(file, "unfinished");
                return result(exit, new byte[]{1}, Optional.empty());
            }, (command, inputs) -> resolved(), SandboxCancellation.never(), root);
            assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                    .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class, error ->
                            assertThat(error.code()).isEqualTo(exit.isPresent()
                                    ? ProviderNativeFailureCode.PROCESS_NONZERO_EXIT
                                    : ProviderNativeFailureCode.RUNTIME_EXECUTION_UNKNOWN));
            assertThat(file).doesNotExist();
        }
    }

    @Test
    void launch_nonzero_cancel_and_unknown_failures_map_to_platform_algebra() {
        assertMapped(SandboxFailureCode.PROCESS_LAUNCH_FAILED,
                ProviderNativeFailureCode.PROCESS_LAUNCH_FAILED);
        assertMapped(SandboxFailureCode.PROCESS_CRASHED,
                ProviderNativeFailureCode.PROCESS_NONZERO_EXIT);
        assertMapped(SandboxFailureCode.PROCESS_TERMINATED_BY_LIMIT,
                ProviderNativeFailureCode.PROCESS_CANCELLED);

        BoundedProcessLauncher unknown = (specification, cancellation) -> {
            throw new IOException("unclassified launcher failure");
        };
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                unknown, (command, inputs) -> resolved(), SandboxCancellation.never());
        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(ProviderNativeFailureCode.RUNTIME_EXECUTION_UNKNOWN));
    }

    @Test
    void failure_preserves_bounded_process_evidence_without_environment_dump() {
        byte[] stdout = "bounded-output".getBytes(StandardCharsets.UTF_8);
        String stderr = "stable diagnostic fixture: process rejected its arguments";
        SandboxFailure sandboxFailure = SandboxFailure.of(
                SandboxFailureCode.PROCESS_CRASHED, "typed process crash", Set.of());
        BoundedProcessLauncher launcher = (specification, cancellation) -> result(
                OptionalInt.of(8),
                new BoundedCapture(stdout, false),
                new BoundedCapture(stderr.getBytes(StandardCharsets.UTF_8), true),
                Optional.of(sandboxFailure));
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(), SandboxCancellation.never());

        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class, failure -> {
                    assertThat(failure.code())
                            .isEqualTo(ProviderNativeFailureCode.PROCESS_NONZERO_EXIT);
                    assertThat(failure.diagnostics()).isEqualTo(Map.of(
                            "sandboxFailureCode", "PROCESS_CRASHED",
                            "processExitCode", "8",
                            "boundedStderr", stderr,
                            "stderrTruncated", "true",
                            "boundedStdoutSize", Integer.toString(stdout.length),
                            "stdoutTruncated", "false"));
                    assertThat(failure.diagnostics().values())
                            .noneMatch(value -> value.contains(UNRELATED_SECRET_ENVIRONMENT_FIXTURE));
                });
    }

    private void assertMapped(
            SandboxFailureCode sandboxCode, ProviderNativeFailureCode expected) {
        SandboxFailure sandboxFailure = SandboxFailure.of(sandboxCode, "typed", Set.of());
        BoundedProcessLauncher launcher = (specification, cancellation) -> result(
                OptionalInt.empty(), new byte[0], Optional.of(sandboxFailure));
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(), SandboxCancellation.never());

        assertThatThrownBy(() -> executor.execute(bundle(), List.of()))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo(expected));
    }

    @Test
    void file_backed_provider_output_is_streamed_without_stdout_capture_bound() throws Exception {
        Path outputFile = root.resolve(ProviderNativeOutputFiles.RENDER_OUTPUT);
        java.nio.file.Files.write(outputFile, new byte[]{99});
        var executions = new java.util.concurrent.atomic.AtomicInteger();
        BoundedProcessLauncher launcher = (specification, cancellation) -> {
            int sequence = executions.incrementAndGet();
            java.nio.file.Files.write(outputFile, new byte[]{(byte) sequence, 2, 3},
                    java.nio.file.StandardOpenOption.CREATE_NEW);
            return result(OptionalInt.of(0), new BoundedCapture(new byte[]{42}, sequence == 2), Optional.empty());
        };
        SandboxRuntimeCommandExecutor executor = new SandboxRuntimeCommandExecutor(
                launcher, (command, inputs) -> resolved(),
                SandboxCancellation.never(), root);

        ProviderExecutionOutput output = executor.execute(bundle(), List.of());
        try (var input = output.content()) {
            assertThat(input.readAllBytes()).containsExactly(1, 2, 3);
        }
        assertThat(java.nio.file.Files.exists(outputFile)).isFalse();
        try (var second = executor.execute(bundle(), List.of()).content()) {
            assertThat(second.readAllBytes()).containsExactly(2, 2, 3);
        }
        assertThat(java.nio.file.Files.exists(outputFile)).isFalse();
    }

    @Test
    void cancelledAttemptRemovesOnlyItsUnpublishedOutput(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var attempt = java.nio.file.Files.createDirectory(root.resolve("attempt"));
        var other = java.nio.file.Files.writeString(root.resolve("other-job"), "preserved");
        var output = attempt.resolve(ProviderNativeOutputFiles.RENDER_OUTPUT);
        var resolution = resolved();
        when(resolution.specification().filesystem().workingDirectory()).thenReturn(attempt);
        BoundedProcessLauncher launcher = (specification, cancellation) -> {
            java.nio.file.Files.writeString(output, "partial");
            return result(OptionalInt.empty(), new byte[0], Optional.of(
                    SandboxFailure.of(SandboxFailureCode.PROCESS_TERMINATED_BY_LIMIT, "cancelled", Set.of())));
        };
        var executor = new SandboxRuntimeCommandExecutor(launcher, (command, inputs) -> resolution, SandboxCancellation.never(), root);
        assertThatThrownBy(() -> executor.execute(bundle(), List.of())).isInstanceOf(ProviderNativeExecutionFailure.class);
        assertThat(output).doesNotExist();
        assertThat(attempt).doesNotExist();
        assertThat(other).hasContent("preserved");
    }

    private static SandboxResolution.Resolved resolved() {
        ProcessRequirement process = mock(ProcessRequirement.class);
        when(process.executable()).thenReturn("/bin/true");
        when(process.arguments()).thenReturn(List.of());
        EffectiveSandboxExecutionSpecification specification =
                mock(EffectiveSandboxExecutionSpecification.class);
        when(specification.process()).thenReturn(process);
        when(specification.filesystem()).thenReturn(mock(
                com.example.platform.sandbox.FilesystemPolicy.class));
        return new SandboxResolution.Resolved(specification);
    }

    private RuntimeExecutionBundle bundle() {
        ExecutableTaskId taskId = mock(ExecutableTaskId.class);
        ProviderBindingPin binding = mock(ProviderBindingPin.class);
        ExecutionAttemptId attempt = ExecutionAttemptId.of("attempt-sandbox-test");
        ExecutionOwnershipGeneration generation = ExecutionOwnershipGeneration.first();
        ProcessInvocationSpec invocation = new ProcessInvocationSpec(
                "/bin/true",
                List.of(),
                Map.of("UNRELATED_SECRET", UNRELATED_SECRET_ENVIRONMENT_FIXTURE),
                Optional.empty());
        ExecutionCommand command = new ExecutionCommand(
                taskId, binding, attempt, generation, 0, invocation);
        return new RuntimeExecutionBundle(taskId, binding, attempt, generation, List.of(command));
    }

    private SandboxExecutionResult result(
            OptionalInt exit, byte[] stdout, Optional<SandboxFailure> failure) {
        return result(exit, new BoundedCapture(stdout, false), failure);
    }

    private SandboxExecutionResult result(
            OptionalInt exit, BoundedCapture stdout, Optional<SandboxFailure> failure) {
        return result(exit, stdout, new BoundedCapture(new byte[0], false), failure);
    }

    private SandboxExecutionResult result(
            OptionalInt exit,
            BoundedCapture stdout,
            BoundedCapture stderr,
            Optional<SandboxFailure> failure) {
        Instant now = Instant.now();
        return new SandboxExecutionResult(exit, stdout, stderr, failure,
                new SandboxExecutionObservation(new SandboxExecutionHandle(1, now),
                        java.nio.file.Path.of("/tmp"), Duration.ZERO,
                        new SandboxCleanupObservation(failure.map(f->f.code()!=SandboxFailureCode.SANDBOX_CLEANUP_FAILED).orElse(true), 0, List.of(), "")));
    }
}
