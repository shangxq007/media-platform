package com.example.platform.bmf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.artifact.app.ArtifactPinService.ArtifactPin;
import com.example.platform.execution.composition.ExecutableTaskMembership;
import com.example.platform.execution.domain.ExecutionInputId;
import com.example.platform.execution.domain.ExecutionOutputId;
import com.example.platform.execution.planning.ExecutionIoProjection.CapabilityRequirementRef;
import com.example.platform.execution.planning.ExecutionIoProjection.InputBinding;
import com.example.platform.execution.planning.ExecutionIoProjection.OutputDeclaration;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.execution.taskgraph.ExecutableInputProjection;
import com.example.platform.execution.taskgraph.ExecutableTask;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.extension.domain.CapabilityRequirement;
import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.render.domain.renderplan.RenderSampleWindow.AudioTrim;
import com.example.platform.render.domain.renderplan.VideoEffectSpec;
import com.example.platform.timeline.semantics.effect.SourceEdgeMask;
import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.sandbox.BubblewrapSandboxCapabilityDetector;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.SandboxResolution;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.CapabilityId;
import com.example.platform.shared.identity.ContractVersion;
import com.example.platform.shared.identity.ContractVersionRange;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.workerfabric.domain.ExecutionAttemptId;
import com.example.platform.workerfabric.domain.ExecutionOwnershipGeneration;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeExecutionFailure;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeFailureCode;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import com.example.platform.workerfabric.domain.providernative.SandboxRuntimeCommandExecutor;
import com.example.platform.workerfabric.reuse.MaterializedArtifact;
import com.example.platform.workerfabric.reuse.MaterializedExecutionInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the actual provider binding, worker sandbox, BMF graph and output stream when a pinned runtime is supplied. */
class BmfCpuWorkerRuntimeIntegrationTest {
    private static final ExecutableTaskId TASK_ID = new ExecutableTaskId("a".repeat(64));
    private static final ExecutionInputId INPUT_ID = new ExecutionInputId("source");
    private static final ExecutionOutputId OUTPUT_ID = new ExecutionOutputId("rendered");

    @TempDir Path temp;

    @Test
    void reverseSpoolPreservesLastChromaRowAndColumnOfOddLogicalGrids() throws Exception {
        var runtime = configuredRuntime();
        var python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve("odd-reverse"));
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                Duration.ofSeconds(40), 2_000_000, launcher.capabilities());
        var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                workspace.outputStagingRoot());
        var window = new BmfCpuTranscodePlan.SourceWindow(MediaTime.ZERO, MediaTime.ofRational(1, 2),
                Optional.of(FrameRate.of(24, 1)), 1, 1, Optional.empty(),
                com.example.platform.timeline.semantics.temporal.PlaybackDirection.REVERSE, Optional.empty());
        for (String size : List.of("427x180", "180x427")) {
            var source = temp.resolve(size + ".mkv");
            runFfmpeg(List.of("-f", "lavfi", "-i", "nullsrc=s=" + size + ":r=24,format=yuv444p,geq=lum=170:cb=128:cr=128",
                    "-frames:v", "16", "-c:v", "ffv1", source.toString()), temp.resolve(size + "-source.log"));
            var processing = com.example.platform.execution.planning.PictureProcessing.parse(
                    "0:" + size.replace('x', ':') + ":limited:unknown:source:0:1:grid2");
            var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.DECODE, INPUT_ID, OUTPUT_ID,
                    Optional.of(window), List.of(), Optional.empty(), Optional.empty(), RenderRaster.DEFAULT,
                    List.of(), null, processing);
            var encoded = temp.resolve(size + ".mp4");
            try (var output = executor.execute(new BmfCpuRuntimeAdapter(python).adapt(plan, context(size)),
                    List.of(materialized(source)))) {
                Files.copy(output.content(), encoded);
            }
            var pixels = temp.resolve(size + ".yuv");
            runFfmpeg(List.of("-i", encoded.toString(), "-an", "-pix_fmt", "yuv444p", "-fps_mode", "passthrough",
                    "-f", "rawvideo", pixels.toString()), temp.resolve(size + "-decode.log"), Path.of(System.getProperty("bmf.test.scoringRuntime")).resolve("ffmpeg"));
            byte[] data = Files.readAllBytes(pixels);
            int planeSize = 427 * 180;
            assertThat(data.length).isGreaterThanOrEqualTo(12 * 3 * planeSize);
            for (int offset = 0; offset < data.length; offset++) {
                int expected = (offset / planeSize) % 3 == 0 ? 170 : 128;
                if (Byte.toUnsignedInt(data[offset]) != expected)
                    throw new AssertionError("Incorrect reverse sample in " + size + " at byte " + offset);
            }
        }
    }

    @Test
    void packagedWorkerRunsPermittedFallbackAndRejectsRequiredDecodeBeforeLaunching() throws Exception {
        var runtime = configuredRuntime();
        var source = Path.of(System.getenv("BMF_TEST_SOURCE"));
        var python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve("placement"));
        byte[] cpuOutput = null;
        for (String preference : List.of("CPU", "PREFER", "REQUIRE")) {
            var policy = BmfStagePlacement.parse("decode=" + preference);
            var binding = BmfCpuProvider.bindingFor(BmfCpuProvider.RUNTIME_BUNDLE_WITH_SNDIO_SHA256, policy);
            var plan = new BmfCpuTranscodePlan(TASK_ID, binding, BmfOperation.DECODE, INPUT_ID, OUTPUT_ID,
                    Optional.of(new BmfCpuTranscodePlan.SourceWindow(MediaTime.ZERO, MediaTime.ofMillis(250))),
                    List.of(), Optional.empty(), Optional.empty(), com.example.platform.render.domain.renderplan.RenderRaster.DEFAULT,
                    List.of(), null, null, policy);
            var context = new RuntimeExecutionContext(TASK_ID, binding, ExecutionAttemptId.of("placement-" + preference),
                    ExecutionOwnershipGeneration.first());
            var command = new BmfCpuRuntimeAdapter(python).adapt(plan, context);
            var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                    Duration.ofSeconds(30), 2_000_000, launcher.capabilities(), policy);
            if (preference.equals("REQUIRE")) {
                try (var prepared = resolver.prepare(command.commands().getFirst(), List.of(materialized(source)))) {
                    assertThat(prepared.resolution()).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                            rejected -> assertThat(rejected.failure().message()).contains("DECODE requires"));
                }
            } else {
                var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                        workspace.outputStagingRoot());
                try (var output = executor.execute(command, List.of(materialized(source)))) {
                    byte[] bytes = output.content().readAllBytes();
                    if (cpuOutput == null) cpuOutput = bytes;
                    else assertThat(bytes).isEqualTo(cpuOutput);
                }
            }
        }
    }

    @Test
    void reverse_hd_crosses_storage_windows_and_retries_after_a_failed_attempt() throws Exception {
        var runtime = configuredRuntime();
        var source = temp.resolve("numbered-hd.mov");
        var filters = new java.util.ArrayList<String>();
        for (int bit = 0; bit < 6; bit++) {
            filters.add("drawbox=x=" + (20 + 40 * bit) + ":y=0:w=36:h=32:c=white:t=fill:enable='gt(bitand(n,"
                    + (1 << bit) + "),0)'");
        }
        runFfmpeg(List.of("-f", "lavfi", "-i", "color=black:s=1920x1080:r=24:d=2",
                "-vf", String.join(",", filters), "-c:v", "mpeg4", "-g", "48", "-bf", "2",
                "-q:v", "4", "-threads", "2", source.toString()), temp.resolve("fixture.log"));

        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve("reverse-workspace"));
        var python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                Duration.ofSeconds(45), 2_000_000, launcher.capabilities());
        var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                workspace.outputStagingRoot());
        var window = new BmfCpuTranscodePlan.SourceWindow(MediaTime.ofRational(6, 24), MediaTime.ofRational(36, 24),
                Optional.of(FrameRate.of(24, 1)), 1, 1, Optional.empty(),
                com.example.platform.timeline.semantics.temporal.PlaybackDirection.REVERSE, Optional.empty());
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.DECODE, INPUT_ID, OUTPUT_ID,
                Optional.of(window), List.of(), Optional.empty(), Optional.empty(), new RenderRaster(1920, 1080));

        // The real sandboxed writer crosses the one-picture quota after opening
        // its spool. Retry the same source window in a fresh attempt workspace.
        var limited = new BmfCpuRuntimeAdapter(python, 1920L * 1080 * 3 / 2);
        assertThatThrownBy(() -> executor.execute(limited.adapt(plan, context("reverse-quota")), List.of(materialized(source))))
                .isInstanceOf(ProviderNativeExecutionFailure.class);
        try (var files = Files.walk(workspace.outputStagingRoot())) {
            assertThat(files.filter(Files::isRegularFile).toList()).isEmpty();
        }

        Path encoded = temp.resolve("reverse-hd.mp4");
        try (var output = executor.execute(new BmfCpuRuntimeAdapter(python).adapt(plan, context("reverse-retry")),
                List.of(materialized(source)))) {
            Files.copy(output.content(), encoded);
        }
        Path gray = temp.resolve("codes.gray");
        runFfmpeg(List.of("-i", encoded.toString(), "-vf", "crop=256:32:0:0", "-frames:v", "36",
                "-f", "rawvideo", "-pix_fmt", "gray", gray.toString()), temp.resolve("reverse-codes.log"));
        var codes = Files.readAllBytes(gray);
        assertThat(codes).hasSize(36 * 256 * 32);
        for (int i = 0; i < 36; i++) {
            int code = 0;
            for (int bit = 0; bit < 6; bit++) {
                if (Byte.toUnsignedInt(codes[i * 256 * 32 + 16 * 256 + 30 + 40 * bit]) > 127) code |= 1 << bit;
            }
            assertThat(code).as("source identity at output frame %s", i).isEqualTo(41 - i);
        }
        try (var files = Files.walk(workspace.outputStagingRoot())) {
            assertThat(files.filter(Files::isRegularFile).toList()).isEmpty();
        }
    }

    @Test
    void reverse_workspace_accepts_hd_at_thirty_seconds_and_checks_picture_boundaries_exactly() {
        var budget = BmfReversePictureWorkspace.DEFAULT_BYTES;
        var limit = java.math.BigInteger.valueOf(720);
        assertThat(BmfReversePictureWorkspace.rejection(1920, 1080, limit, budget)).isEmpty();
        assertThat(BmfReversePictureWorkspace.rejection(3840, 2160, java.math.BigInteger.valueOf(258), budget)).isEmpty();
        assertThat(BmfReversePictureWorkspace.rejection(3840, 2160, java.math.BigInteger.valueOf(259), budget)).isPresent();
        assertThat(BmfReversePictureWorkspace.rejection(4097, 480, java.math.BigInteger.ONE, budget)).isPresent();
        assertThat(BmfReversePictureWorkspace.rejection(3, 3, java.math.BigInteger.ONE, 17)).isEmpty();
        assertThat(BmfReversePictureWorkspace.rejection(3, 3, java.math.BigInteger.ONE, 16)).isPresent();
        assertThat(BmfReversePictureWorkspace.rejection(3, 3, java.math.BigInteger.ONE, 26, true)).isPresent();
        assertThat(BmfReversePictureWorkspace.rejection(3, 3, java.math.BigInteger.ONE, 27, true)).isEmpty();
    }

    @Test
    void real_graph_runs_under_the_native_worker_sandbox_and_returns_media_bytes() throws Exception {
        Path runtimeRoot = configuredRuntime();
        Path source = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("source.mp4"));
        var binding = BmfCpuRuntimeBindingFactory.create(
                runtimeRoot.resolve("host-bundle/usr/bin/python3.9"), runtimeRoot,
                temp.resolve("workspace"), Duration.ofSeconds(30), 2_000_000,
                SandboxCancellation.never());
        byte[] bytes;
        try (var output = binding.execute(task(), context("success"), List.of(materialized(source)))) {
            bytes = output.content().readAllBytes();
        }
        assertThat(bytes.length).isGreaterThan(1000);
        assertThat(new String(bytes, 4, 4, java.nio.charset.StandardCharsets.US_ASCII))
                .isEqualTo("ftyp");
        String preserved = System.getenv("BMF_TEST_OUTPUT");
        if (preserved != null && !preserved.isBlank()) {
            Files.write(Path.of(preserved), bytes);
        }
    }

    @Test
    void retimed_audio_does_not_resample_excluded_native_samples() throws Exception {
        var runtime = configuredRuntime();
        var python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve("authored-audio"));
        var executor = new SandboxRuntimeCommandExecutor(launcher,
                new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                        Duration.ofSeconds(30), 2_000_000, launcher.capabilities()),
                SandboxCancellation.never(), workspace.outputStagingRoot());
        var end = MediaTime.parse("1/1");
        var window = new BmfCpuTranscodePlan.SourceWindow(MediaTime.ZERO, end, Optional.empty(), 1, 2,
                Optional.of(new AudioTrim(MediaTime.ZERO, end)));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.AUDIO_DECODE,
                INPUT_ID, OUTPUT_ID, Optional.of(window));
        for (int rate : List.of(32000, 44100, 48000, 96000)) {
            byte[][] vectors = new byte[2][];
            for (int i = 0; i < 2; i++) {
                String tag = "native-trim-" + rate + "-" + i;
                Path wave = trimmedAudioFixture(rate, i == 0 ? 0 : 32767, tag);
                Path encoded = temp.resolve(tag + ".mp4");
                var bundle = new BmfCpuRuntimeAdapter(python).adapt(plan, context(tag));
                try (var output = executor.execute(bundle, List.of(materialized(wave)))) {
                    Files.copy(output.content(), encoded);
                }
                Path decoded = temp.resolve(tag + ".f32le");
                runFfmpeg(List.of("-i", encoded.toString(), "-vn", "-f", "f32le", decoded.toString()),
                        temp.resolve(tag + "-decode.log"));
                vectors[i] = Files.readAllBytes(decoded);
            }
            assertThat(vectors[0]).as("native rate %d Hz", rate).isEqualTo(vectors[1]);
            assertThat(vectors[0].length).isGreaterThanOrEqualTo(96_000 * 2 * Float.BYTES);
            var pcm = java.nio.ByteBuffer.wrap(vectors[0]).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            assertThat(rms(pcm, 0, 1.97, 1.99)).isGreaterThan(.2);
            assertThat(rms(pcm, 1, 1.97, 1.99)).isGreaterThan(.1);
        }
    }

    private Path trimmedAudioFixture(int rate, int excluded, String tag) throws Exception {
        int samples = rate + rate / 10;
        int block = 2 * Short.BYTES;
        var wav = java.nio.ByteBuffer.allocate(44 + block * samples).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + block * samples)
                .put(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(16)
                .putShort((short) 1).putShort((short) 2).putInt(rate).putInt(rate * block)
                .putShort((short) block).putShort((short) 16)
                .put(new byte[]{'d', 'a', 't', 'a'}).putInt(block * samples);
        for (int sample = 0; sample < samples; sample++) {
            int left = sample >= rate ? excluded : sample >= rate * 9 / 10 ? 12000 : 0;
            int right = sample >= rate ? excluded : sample >= rate * 9 / 10 ? -9000 : 0;
            wav.putShort((short) left).putShort((short) right);
        }
        return Files.write(temp.resolve(tag + ".wav"), wav.array());
    }

    @Test
    void corrupt_input_fails_through_the_native_process_error_path() throws Exception {
        Path runtimeRoot = configuredRuntime();
        Path source = Files.writeString(temp.resolve("corrupt.mp4"), "not media");
        var binding = BmfCpuRuntimeBindingFactory.create(
                runtimeRoot.resolve("host-bundle/usr/bin/python3.9"), runtimeRoot,
                temp.resolve("failure-workspace"), Duration.ofSeconds(30), 2_000_000,
                SandboxCancellation.never());
        assertThatThrownBy(() -> binding.execute(task(), context("corrupt"),
                List.of(materialized(source))))
                .isInstanceOfSatisfying(ProviderNativeExecutionFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(ProviderNativeFailureCode.PROCESS_NONZERO_EXIT));
    }

    @Test
    void native_rasters_share_one_scoped_mount_per_profile_and_leave_no_file_on_close() throws Exception {
        Path runtime = configuredRuntime();
        Path source = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("native-subtitle.mp4"));
        Path python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime,
                BmfSandboxWorkspace.under(temp.resolve("subtitle-workspace")), Duration.ofSeconds(30),
                2_000_000, launcher.capabilities());
        var seconds = MediaTime.ofMillis(3500);
        String text = String.join("\n", java.util.Collections.nCopies(6, "鬱永🌻🦋🦚🍉"));
        var cue = new com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.CueRaster(
                0, 84, MediaTime.ZERO, MediaTime.ZERO, "0;100000;550000;1000000",
                new com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.BlockRasterRecipe(text, 304, 44, null));
        var serif = new com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.CueRaster(
                0, 84, MediaTime.ZERO, MediaTime.ZERO, cue.samples(),
                new com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.BlockRasterRecipe(
                        text, 304, 44, "noto-serif-sc-color-emoji-v1"));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(),
                List.of(new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, seconds)),
                Optional.of(seconds), Optional.of(FrameRate.of(24, 1)), new RenderRaster(1600, 1200),
                List.of(cue, serif, cue));
        var command = new BmfCpuRuntimeAdapter(python).adapt(plan, context("native-subtitle")).commands().getFirst();
        Path attachment;
        Path alternate;
        try (var prepared = resolver.prepare(command, List.of(materialized(source)))) {
            var ready = (com.example.platform.sandbox.SandboxResolution.Resolved) prepared.resolution();
            var mounts = ready.specification().filesystem().readOnlyInputs().stream()
                    .filter(file -> file.getFileName().toString().matches("block-[0-9]+\\.png")).toList();
            assertThat(mounts).hasSize(2);
            attachment = mounts.stream().filter(p -> p.endsWith("block-0.png")).findFirst().orElseThrow();
            alternate = mounts.stream().filter(p -> p.endsWith("block-1.png")).findFirst().orElseThrow();
            assertThat(Files.mismatch(attachment, alternate)).isNotEqualTo(-1L);
            var args = ready.specification().process().arguments();
            assertThat(args.getLast()).isEqualTo(args.get(args.size() - 3));
            assertThat(args.getLast()).isNotEqualTo(args.get(args.size() - 2));
            assertThat(Files.size(attachment)).isGreaterThan(131072);
            assertThat(ready.specification().process().arguments().getLast()).contains(",/sandbox-inputs/input-");
            var image = javax.imageio.ImageIO.read(attachment.toFile());
            assertThat(image.getWidth()).isEqualTo(1520);
            assertThat(image.getHeight()).isEqualTo(1940);
        }
        assertThat(Files.exists(attachment)).isFalse();
        assertThat(Files.exists(alternate)).isFalse();
        assertThat(Files.exists(attachment.getParent())).isFalse();
    }

    @Test
    void encodeHonorsMinimumSquareRasterAndOneFrameExtent() throws Exception {
        Path runtime = configuredRuntime();
        var raster = new RenderRaster(16, 16);
        assertThat(BmfCpuProvider.STATIC_COMPATIBILITY.mediaLowering().supportsRaster(raster)).isTrue();
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.ENCODE,
                INPUT_ID, OUTPUT_ID, Optional.empty(), List.of(), Optional.of(MediaTime.ofMillis(1000)),
                Optional.of(FrameRate.of(1, 1)), raster);
        var input = materialized(Path.of(System.getenv("BMF_TEST_SOURCE")));
        Path encoded = executeVideo(runtime, "square", plan, List.of(input), Duration.ofSeconds(30));
        assertDecodedFrames(encoded, raster, 1);
    }

    private void assertDecodedFrames(Path encoded, RenderRaster raster, int count) throws Exception {
        Path hashes = temp.resolve(encoded.getFileName() + ".frames");
        runFfmpeg(List.of("-xerror", "-c:v", "h264", "-i", encoded.toString(), "-an", "-fps_mode", "passthrough",
                "-f", "framehash", hashes.toString()), temp.resolve(encoded.getFileName() + ".log"),
                Path.of(System.getProperty("bmf.test.scoringRuntime")).resolve("ffmpeg"));
        var lines = Files.readAllLines(hashes);
        assertThat(lines).contains("#dimensions 0: " + raster.width() + "x" + raster.height());
        assertThat(lines.stream().filter(line -> !line.startsWith("#")).toList()).hasSize(count);
    }

    @Test
    void delayedOverlayAndAacPaddingStayInsideTheAuthoredExtent() throws Exception {
        Path runtime = configuredRuntime();
        Path source = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("base.mp4"));
        Path sound = trimmedAudioFixture(48000, 0, "boundary");
        var raster = new RenderRaster(320, 240);
        var end = MediaTime.ofMillis(2000);
        var rate = FrameRate.of(24, 1);
        var overlayId = new ExecutionInputId("overlay");
        var audioId = new ExecutionInputId("sound");
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(), List.of(
                    new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, end),
                    new BmfCpuTranscodePlan.TimedInput(overlayId, MediaTime.ofMillis(500), MediaTime.ofMillis(1500), 1, false),
                    new BmfCpuTranscodePlan.TimedInput(audioId, MediaTime.ZERO, end, 2, true)),
                Optional.of(end), Optional.of(rate), raster);
        var first = materialized(source);
        var overlay = new MaterializedExecutionInput(overlayId, first.artifactPin(), first.materializedArtifact());
        var audioPin = new ArtifactPin(new ArtifactId("sound"), ContentDigest.sha256(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(sound)))));
        var audio = new MaterializedExecutionInput(audioId, audioPin,
                new MaterializedArtifact(audioPin, sound, Files.size(sound)));
        Path mixed = executeVideo(runtime, "bounded-mix", plan, List.of(first, overlay, audio), Duration.ofSeconds(45));
        assertDecodedFrames(mixed, raster, 48);
        var encode = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_ENCODE,
                INPUT_ID, OUTPUT_ID, Optional.empty(), List.of(), Optional.of(end), Optional.of(rate), raster);
        Path encoded = executeVideo(runtime, "bounded-mux", encode, List.of(materialized(mixed)), Duration.ofSeconds(45));
        assertDecodedFrames(encoded, raster, 48);
        var tools = Path.of(System.getProperty("bmf.test.scoringRuntime"));
        var probe = new ProcessBuilder(tools.resolve("ffprobe").toString(), "-v", "error", "-select_streams", "a:0",
                "-show_entries", "stream=sample_rate,duration_ts,time_base", "-of", "default=nw=1", encoded.toString());
        probe.environment().put("LD_LIBRARY_PATH", tools.toString());
        var result = probe.redirectOutput(temp.resolve("duration").toFile()).start();
        assertThat(result.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(result.exitValue()).isZero();
        assertThat(Files.readAllLines(temp.resolve("duration"))).contains("sample_rate=48000", "time_base=1/48000", "duration_ts=96000");
    }

    @Test
    void repeated_materialized_source_keeps_each_input_and_sandbox_runtime_addressable() throws Exception {
        Path runtime = configuredRuntime();
        Path source = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("a-shared.mp4"));
        Path followingSource = Files.copy(source, temp.resolve("z-following.mp4"));
        var repeated = new ExecutionInputId("same-source-second-clip");
        var following = new ExecutionInputId("following-source-clip");
        var midpoint = MediaTime.ofMillis(2000);
        var thirdStart = MediaTime.ofMillis(4000);
        var end = MediaTime.ofMillis(6000);
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(),
                List.of(new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, midpoint),
                        new BmfCpuTranscodePlan.TimedInput(repeated, midpoint, thirdStart),
                        new BmfCpuTranscodePlan.TimedInput(following, thirdStart, end)),
                Optional.of(end), Optional.of(FrameRate.of(24, 1)), RenderRaster.DEFAULT);
        var first = materialized(source);
        var second = new MaterializedExecutionInput(repeated, first.artifactPin(), first.materializedArtifact());
        var third = new MaterializedExecutionInput(following, first.artifactPin(),
                new MaterializedArtifact(first.artifactPin(), followingSource, Files.size(followingSource)));
        Path encoded = executeVideo(runtime, "repeated-source", plan, List.of(first, second, third), Duration.ofSeconds(30));
        assertThat(Files.size(encoded)).isGreaterThan(1000);
        try (var stream = Files.newInputStream(encoded)) {
            stream.skipNBytes(4);
            assertThat(new String(stream.readNBytes(4), java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("ftyp");
        }
        assertDecodedFrames(encoded, RenderRaster.DEFAULT, 6 * 24);
    }

    @Test
    void nonzero_placement_scale_curve_executes_in_the_pinned_native_graph() throws Exception {
        Path runtime = configuredRuntime();
        Path source = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("scale-source.mp4"));
        Path python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve("scale-workspace"));
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                Duration.ofSeconds(45), 2_000_000, launcher.capabilities());
        var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                workspace.outputStagingRoot());
        var duration = MediaTime.parse("3/1");
        var axes = new BmfCpuTranscodePlan.VideoPlacement(.0625, .05, .5, .4, 0, 0, 1, 0, 1, 1);
        var ramp = com.example.platform.render.domain.renderplan.RenderDependency.ScaleRamp.parseSamples(
                "1/2;1000000|49/24;1500000|5/2;1000000");
        var input = new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.parse("1/1"), MediaTime.parse("4/1"),
                0, false, 1, false, 0, axes, com.example.platform.render.domain.renderplan.VideoEffectSpec.IDENTITY,
                MediaTime.ZERO, duration, MediaTime.ZERO, Optional.empty(), Optional.empty(), Optional.of(ramp));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(), List.of(input), Optional.of(MediaTime.parse("4/1")),
                Optional.of(FrameRate.of(24, 1)), new RenderRaster(320, 240), List.of());
        var commands = new BmfCpuRuntimeAdapter(python).adapt(plan, context("animated-scale"));
        try (var output = executor.execute(commands, List.of(materialized(source)))) {
            byte[] bytes = output.content().readAllBytes();
            assertThat(bytes.length).isGreaterThan(1000);
            assertThat(new String(bytes, 4, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("ftyp");
        } catch (ProviderNativeExecutionFailure failure) {
            throw new AssertionError(failure.diagnostics().getOrDefault("boundedStderr", failure.getMessage()), failure);
        }
    }

    @Test
    void animated_effective_unity_retains_native_stripe_contrast() throws Exception {
        Path runtime = configuredRuntime();
        var source = scaleSource("stripes", List.of("-vf", "drawgrid=w=8:h=0:t=4:c=black"));
        var reference = renderScale(runtime, source, "reference", 1, null);
        var animated = renderScale(runtime, source, "effective-unity", .1, "1/2;1000000|3/2;10000000");

        // Full crop, zero rotation, and an integer-aligned anchor. Sample stripe centers
        // away from the codec edge, not the envelope of the clip.
        int dark = 60 * 320 * 240 + 80 * 320 + 10;
        int light = dark + 4;
        assertThat(Byte.toUnsignedInt(reference[light]) - Byte.toUnsignedInt(reference[dark]))
                .isGreaterThanOrEqualTo(235);
        for (int pixel : new int[]{dark, light}) {
            assertThat(Math.abs(Byte.toUnsignedInt(animated[pixel]) - Byte.toUnsignedInt(reference[pixel])))
                    .isLessThanOrEqualTo(12);
        }
    }

    @Test
    void animated_minification_matches_static_stripe_contrast_through_opening_and_motion_onset() throws Exception {
        Path runtime = configuredRuntime();
        var source = scaleSource("minification-stripes", List.of("-vf", "drawgrid=w=8:h=0:t=4:c=black"));
        var animated = renderScale(runtime, source, "minification-animated", .1, "1/2;1000000|3/2;10000000");
        var staticSmall = renderScale(runtime, source, "minification-static", .1, null);
        var staticMoving = renderScale(runtime, source, "minification-first-moving", .1375, null);

        for (int frame = 0; frame <= 12; frame++) {
            var actual = stripePercentiles(animated, frame, 2, 30, 6, 12);
            var expected = stripePercentiles(staticSmall, frame, 2, 30, 6, 12);
            assertThat(actual[2] - actual[0]).as("opening frame %d luma spread", frame).isLessThanOrEqualTo(22);
            for (int i = 0; i < actual.length; i++) {
                assertThat(Math.abs(actual[i] - expected[i])).as("opening frame %d percentile %d", frame, i)
                        .isLessThanOrEqualTo(10);
            }
        }
        // This is a genuine moving sample at 11/8×, 44×33, not the last hold.
        var actual = stripePercentiles(animated, 13, 3, 41, 9, 16);
        var expected = stripePercentiles(staticMoving, 13, 3, 41, 9, 16);
        for (int i = 0; i < actual.length; i++) {
            assertThat(Math.abs(actual[i] - expected[i])).as("first moving frame percentile %d", i)
                    .isLessThanOrEqualTo(12);
        }
    }

    private static int[] stripePercentiles(byte[] frames, int frame, int left, int right, int top, int bottom) {
        int[] luma = new int[(right - left) * (bottom - top)];
        int i = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                luma[i++] = Byte.toUnsignedInt(frames[frame * 320 * 240 + y * 320 + x]);
            }
        }
        java.util.Arrays.sort(luma);
        return java.util.stream.IntStream.of(10, 50, 90)
                .map(p -> luma[(p * luma.length + 99) / 100 - 1]).toArray();
    }

    @Test
    void animated_scale_keeps_the_authored_side_of_an_exact_output_frame() throws Exception {
        Path runtime = configuredRuntime();
        var source = scaleSource("solid", List.of());
        var equal = renderScale(runtime, source, "at-frame", .5,
                "99999999999999999/100000000000000000;1000000|1/1;1500000");
        var later = renderScale(runtime, source, "after-frame", .5,
                "1/1;1000000|100000000000000001/100000000000000000;1500000");

        assertThat(widthsAtCut(equal)).containsExactly(160, 240, 240);
        assertThat(widthsAtCut(later)).containsExactly(160, 160, 240);
    }

    @Test
    void translucentScreenOverTransparencyFlattensAgainstFullRangeRgbBlack() throws Exception {
        Path runtime = configuredRuntime();
        Path source = scaleSource("white-layer", List.of());
        var placement = new BmfCpuTranscodePlan.VideoPlacement(0, 0, 1, 1, 0, 0, 1, 0, 1, .6);
        var effect = new VideoEffectSpec(0, 1, 1, false, 0, 0, true, Optional.empty(), 0,
                Optional.empty(), new PictureLayer(null, PictureLayer.Blend.SCREEN));
        var duration = MediaTime.parse("3/1");
        var input = new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, duration,
                0, false, 1, false, 0, placement, effect, MediaTime.ZERO, duration, MediaTime.ZERO);
        byte[] luma = renderVideo(runtime, source, "translucent-screen", input);
        assertThat(Byte.toUnsignedInt(luma[24 * 320 * 240 + 120 * 320 + 160])).isBetween(150, 156);
    }

    @Test
    void magnifiedMaskExcludesTheCenterAtEqualityAndUsesExactRangeElapsed() throws Exception {
        Path runtime = configuredRuntime();
        Path source = temp.resolve("wide.mkv");
        runFfmpeg(List.of("-f", "lavfi", "-i", "color=white:s=800x240:r=24:d=3", "-c:v", "ffv1", source.toString()),
                temp.resolve("wide-source.log"));
        assertMaskFrames(runtime, source, "decreasing", 503126, 503124, MediaTime.ZERO, List.of(170, 160, 160));
        assertMaskFrames(runtime, source, "increasing", 503124, 503126, MediaTime.ZERO, List.of(160, 160, 170));
        // This crop offset rounds to zero on the nine-decimal FFmpeg placement clock.
        assertMaskFrames(runtime, source, "past-center", 503124, 503126,
                MediaTime.parse("1/10000000000000000"), List.of(160, 170, 170));
    }

    private void assertMaskFrames(Path runtime, Path source, String tag, int first, int last, MediaTime elapsed,
                                  List<Integer> expected) throws Exception {
        var mask = new SourceEdgeMask(MediaTime.parse("23/24"), first, MediaTime.parse("25/24"), last);
        var transform = new BmfCpuTranscodePlan.VideoPlacement(0, 0, 1, 1, 0, .4825, .5225, 0, 1, 1);
        var effect = new VideoEffectSpec(0, 1, 1, false, 0, 0, true, Optional.of(mask));
        var input = new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, MediaTime.parse("3/1"),
                0, false, 1, false, 0, transform, effect, elapsed, MediaTime.parse("4/1"), MediaTime.ZERO);
        var widths = widthsAtCut(renderVideo(runtime, source, tag, input), 128);
        for (int i = 0; i < expected.size(); i++) {
            assertThat(widths.get(i)).as("%s frame %d", tag, 23 + i).isBetween(expected.get(i) - 2, expected.get(i) + 2);
        }
    }

    private static List<Integer> widthsAtCut(byte[] frames) {
        return widthsAtCut(frames, 205);
    }

    private static List<Integer> widthsAtCut(byte[] frames, int threshold) {
        return java.util.stream.IntStream.rangeClosed(23, 25).map(frame -> {
            int offset = frame * 320 * 240 + 20 * 320;
            int right = 0;
            while (right < 320 && Byte.toUnsignedInt(frames[offset + right]) >= threshold) right++;
            return right;
        }).boxed().toList();
    }

    private Path scaleSource(String tag, List<String> filters) throws Exception {
        Path input = temp.resolve(tag + ".mkv");
        var args = new java.util.ArrayList<>(List.of("-f", "lavfi", "-i", "color=white:s=320x240:r=24:d=3"));
        args.addAll(filters);
        args.addAll(List.of("-c:v", "ffv1", input.toString()));
        runFfmpeg(args, temp.resolve(tag + "-source.log"));
        return input;
    }

    private byte[] renderScale(Path runtime, Path source, String tag, double axes, String samples) throws Exception {
        var duration = MediaTime.parse("3/1");
        var transform = new BmfCpuTranscodePlan.VideoPlacement(0, 0, axes, axes, 0, 0, 1, 0, 1, 1);
        var ramp = Optional.ofNullable(samples)
                .map(com.example.platform.render.domain.renderplan.RenderDependency.ScaleRamp::parseSamples);
        var input = new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, duration, 0, false, 1,
                false, 0, transform, com.example.platform.render.domain.renderplan.VideoEffectSpec.IDENTITY,
                MediaTime.ZERO, duration, MediaTime.ZERO, Optional.empty(), Optional.empty(), ramp);
        return renderVideo(runtime, source, tag, input);
    }

    private Path executeVideo(Path runtime, String tag, BmfCpuTranscodePlan plan,
                              List<MaterializedExecutionInput> inputs, Duration timeout) throws Exception {
        Path python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve(tag + "-workspace"));
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                timeout, 2_000_000, launcher.capabilities());
        var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                workspace.outputStagingRoot());
        Path encoded = temp.resolve(tag + ".mp4");
        try (var output = executor.execute(new BmfCpuRuntimeAdapter(python).adapt(plan, context(tag)), inputs)) {
            Files.copy(output.content(), encoded);
        }
        return encoded;
    }

    private byte[] renderVideo(Path runtime, Path source, String tag, BmfCpuTranscodePlan.TimedInput input) throws Exception {
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(), List.of(input), Optional.of(MediaTime.parse("3/1")),
                Optional.of(FrameRate.of(24, 1)), new RenderRaster(320, 240), List.of());
        Path encoded = executeVideo(runtime, tag, plan, List.of(materialized(source)), Duration.ofSeconds(45));
        Path decoded = temp.resolve(tag + ".gray");
        runFfmpeg(List.of("-i", encoded.toString(), "-f", "rawvideo", "-pix_fmt", "gray", decoded.toString()),
                temp.resolve(tag + "-decode.log"));
        var frames = Files.readAllBytes(decoded);
        assertThat(frames.length).isEqualTo(72 * 320 * 240);
        return frames;
    }

    private static void runFfmpeg(List<String> args, Path log) throws Exception {
        runFfmpeg(args, log, Path.of("/usr/bin/ffmpeg"));
    }

    private static void runFfmpeg(List<String> args, Path log, Path ffmpeg) throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(ffmpeg), "host FFmpeg is required to generate/score pixel fixtures");
        var command = new java.util.ArrayList<>(List.of(ffmpeg.toString(), "-v", "error", "-nostdin"));
        command.addAll(args);
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        if (!ffmpeg.equals(Path.of("/usr/bin/ffmpeg"))) process.environment().put("LD_LIBRARY_PATH", ffmpeg.getParent().toString());
        var child = process.start();
        if (!child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
            child.destroyForcibly();
            throw new AssertionError("fixture FFmpeg timed out");
        }
        assertThat(child.exitValue()).as(Files.readString(log)).isZero();
    }

    @Test
    void nativeStereoGainUsesCroppedClipTimeAndHonorsMute() throws Exception {
        Path runtime = configuredRuntime();
        Path video = Files.copy(Path.of(System.getenv("BMF_TEST_SOURCE")), temp.resolve("gain-video.mp4"));
        Path audio = temp.resolve("gain-stereo.wav");
        runFfmpeg(List.of("-f", "lavfi", "-i",
                "aevalsrc=0.16*sin(2*PI*437*t)|0.11*sin(2*PI*881*t):s=48000:d=3",
                "-c:a", "pcm_s16le", audio.toString()), temp.resolve("gain-source.log"));
        var gains = Optional.of(com.example.platform.render.domain.renderplan.RenderDependency.GainRamp.parseSamples(
                "0;1000000|1/2;1000000|3/2;250000|2/1;250000|5/2;0"));
        var staticPcm = renderStereoGain(runtime, video, audio, "gain-static", Optional.empty(), false);
        var animated = renderStereoGain(runtime, video, audio, "gain-animated", gains, false);
        var muted = renderStereoGain(runtime, video, audio, "gain-muted", gains, true);
        for (int channel = 0; channel < 2; channel++) {
            assertThat(rms(animated, channel, 1.15, 1.35) / rms(staticPcm, channel, 1.15, 1.35))
                    .isBetween(.22, .28);
            assertThat(rms(animated, channel, .4, .6) / rms(staticPcm, channel, .4, .6))
                    .isBetween(.57, .68);
            assertThat(rms(animated, channel, 2.25, 2.5)).isLessThan(.001);
            assertThat(rms(muted, channel, .4, .6)).isLessThan(.001);
        }
    }

    private java.nio.FloatBuffer renderStereoGain(Path runtime, Path video, Path source, String tag,
            Optional<com.example.platform.render.domain.renderplan.RenderDependency.GainRamp> gains, boolean mute) throws Exception {
        var python = runtime.resolve("host-bundle/usr/bin/python3.9");
        var launcher = BubblewrapSandboxCapabilityDetector.detect().launcher().orElseThrow();
        var workspace = BmfSandboxWorkspace.under(temp.resolve(tag));
        var resolver = new BmfSandboxExecutionPolicyResolver(python, runtime, workspace,
                Duration.ofSeconds(45), 2_000_000, launcher.capabilities());
        var executor = new SandboxRuntimeCommandExecutor(launcher, resolver, SandboxCancellation.never(),
                workspace.outputStagingRoot());
        var duration = MediaTime.parse("3/1");
        var audioId = new ExecutionInputId("stereo-tone");
        var audio = new BmfCpuTranscodePlan.TimedInput(audioId, MediaTime.ZERO, duration, 1, true,
                .6, mute, .2, BmfCpuTranscodePlan.VideoPlacement.IDENTITY,
                com.example.platform.render.domain.renderplan.VideoEffectSpec.IDENTITY,
                MediaTime.parse("1/2"), MediaTime.parse("4/1"), MediaTime.ZERO,
                Optional.empty(), Optional.empty(), Optional.empty(), gains);
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.MULTITRACK_COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(),
                List.of(new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, duration), audio),
                Optional.of(duration), Optional.of(FrameRate.of(24, 1)), new RenderRaster(320, 240), List.of());
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source));
        var pin = new ArtifactPin(new ArtifactId("bmf-audio"), ContentDigest.sha256(HexFormat.of().formatHex(digest)));
        var input = new MaterializedExecutionInput(audioId, pin, new MaterializedArtifact(pin, source, Files.size(source)));
        Path encoded = temp.resolve(tag + ".mp4");
        try (var output = executor.execute(new BmfCpuRuntimeAdapter(python).adapt(plan, context(tag)),
                List.of(materialized(video), input))) {
            Files.copy(output.content(), encoded);
        } catch (ProviderNativeExecutionFailure failure) {
            throw new AssertionError(failure.diagnostics().getOrDefault("boundedStderr", failure.getMessage()), failure);
        }
        Path decoded = temp.resolve(tag + ".f32le");
        runFfmpeg(List.of("-i", encoded.toString(), "-vn", "-f", "f32le", "-ac", "2", "-ar", "48000", decoded.toString()),
                temp.resolve(tag + "-decode.log"));
        return java.nio.ByteBuffer.wrap(Files.readAllBytes(decoded)).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
    }

    private static double rms(java.nio.FloatBuffer pcm, int channel, double from, double to) {
        int first = (int) (from * 48_000), end = (int) (to * 48_000);
        double sum = 0;
        for (int i = first; i < end; i++) {
            double v = pcm.get(2 * i + channel);
            sum += v * v;
        }
        return Math.sqrt(sum / (end - first));
    }

    private static Path configuredRuntime() {
        String root = System.getenv("BMF_TEST_RUNTIME_ROOT");
        String source = System.getenv("BMF_TEST_SOURCE");
        Assumptions.assumeTrue(root != null && source != null,
                "controlled BMF runtime and source are not configured");
        Path runtime = Path.of(root).toAbsolutePath().normalize();
        assertThat(BmfRuntimeBundleVerifier.verify(runtime)).isTrue();
        return runtime;
    }

    private static ExecutableTask task() {
        var task = mock(ExecutableTask.class);
        var membership = mock(ExecutableTaskMembership.class);
        var unit = mock(PhysicalPlanUnit.class);
        var input = mock(ExecutableInputProjection.class);
        when(task.id()).thenReturn(TASK_ID);
        when(task.providerBindingPin()).thenReturn(BmfCpuProvider.BINDING);
        when(task.memberships()).thenReturn(List.of(membership));
        when(membership.physicalPlanUnit()).thenReturn(unit);
        when(unit.operationKey()).thenReturn("transcode");
        when(unit.capabilityRequirementRefs()).thenReturn(List.of(
                new CapabilityRequirementRef(CapabilityRequirement.of(
                        CapabilityId.of("media.transcode"),
                        ContractVersionRange.exactly(ContractVersion.of(1, 0))))));
        when(unit.executionIntentRefs()).thenReturn(List.of());
        when(unit.typedInputs()).thenReturn(List.of(mock(InputBinding.class)));
        when(unit.typedOutputs()).thenReturn(List.of(mock(OutputDeclaration.class)));
        when(task.requiredRuntimeInputs()).thenReturn(List.of(input));
        when(input.inputId()).thenReturn(INPUT_ID);
        when(task.authoritativeOutputIds()).thenReturn(List.of(OUTPUT_ID));
        return task;
    }

    private static MaterializedExecutionInput materialized(Path source) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source));
        var pin = new ArtifactPin(new ArtifactId("bmf-source"),
                ContentDigest.sha256(HexFormat.of().formatHex(digest)));
        return new MaterializedExecutionInput(INPUT_ID, pin,
                new MaterializedArtifact(pin, source, Files.size(source)));
    }

    private static RuntimeExecutionContext context(String attempt) {
        return new RuntimeExecutionContext(TASK_ID, BmfCpuProvider.BINDING,
                ExecutionAttemptId.of(attempt), ExecutionOwnershipGeneration.first());
    }
}
