package com.example.platform.bmf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.execution.composition.ExecutableTaskMembership;
import com.example.platform.execution.domain.ExecutionInputId;
import com.example.platform.execution.domain.ExecutionOutputId;
import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.planning.ExecutionIoProjection.CapabilityRequirementRef;
import com.example.platform.execution.planning.ExecutionIoProjection.InputBinding;
import com.example.platform.execution.planning.ExecutionIoProjection.OutputDeclaration;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.execution.taskgraph.ExecutableInputProjection;
import com.example.platform.execution.taskgraph.ExecutableTask;
import com.example.platform.execution.taskgraph.ExecutableTaskId;
import com.example.platform.extension.domain.CapabilityRequirement;
import com.example.platform.render.domain.renderplan.RenderDependency;
import com.example.platform.render.domain.renderplan.RenderExtent;
import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.render.domain.renderplan.RenderSampleWindow;
import com.example.platform.sandbox.SandboxResolution;
import com.example.platform.sandbox.SandboxRuntimeCapabilities;
import com.example.platform.shared.capability.CapabilityId;
import com.example.platform.shared.capability.ContractVersion;
import com.example.platform.shared.capability.ContractVersionRange;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.workerfabric.domain.ExecutionAttemptId;
import com.example.platform.workerfabric.domain.ExecutionOwnershipGeneration;
import com.example.platform.workerfabric.domain.providernative.ExecutionCommand;
import com.example.platform.workerfabric.domain.providernative.ProcessInvocationSpec;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeExecutionFailure;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeFailureCode;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import com.example.platform.workerfabric.domain.providernative.StaticProviderExecutionContext;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BmfCpuTranscodeSeamsTest {
    @org.junit.jupiter.api.Test
    void nativeSourceCropTokensRetainEveryAuthoredMicroUnit() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var rows = json.readTree(java.nio.file.Path.of("../contracts/media/spatial-crop-vectors.json").toFile());
        for (var row : rows) {
            int size = row.path("size").intValue();
            int low = row.path("leftMicros").intValue(), high = row.path("rightMicros").intValue();
            var placement = new BmfCpuTranscodePlan.VideoPlacement(0, 0, 1, 1, 0,
                    low, high, low, high, 1, 1, 1, 0, 0);
            var token = placement.cropToken().split(",");
            for (int axis = 0; axis < 4; axis += 2) {
                int first = new java.math.BigDecimal(token[axis]).movePointRight(6).intValueExact();
                int last = new java.math.BigDecimal(token[axis + 1]).movePointRight(6).intValueExact();
                assertThat(first).isEqualTo(low);
                assertThat(last).isEqualTo(high);
                long start = Math.min(size - 1, Math.ceilDiv(2L * size * first - 1_000_000, 2_000_000L));
                long end = Math.ceilDiv(2L * size * last - 1_000_000, 2_000_000L);
                assertThat(start).as(row.path("name").asText()).isEqualTo(row.path("start").longValue());
                assertThat(Math.max(1, end - start)).isEqualTo(row.path("length").longValue());
            }
        }
    }

    private static final ExecutableTaskId TASK_ID = new ExecutableTaskId("a".repeat(64));
    private static final ExecutionInputId INPUT_ID = new ExecutionInputId("source");
    private static final ExecutionOutputId OUTPUT_ID = new ExecutionOutputId("rendered");
    private static final ContractVersionRange RANGE =
            ContractVersionRange.exactly(ContractVersion.of(1, 0));

    @Test
    void exact_single_input_render_units_lower_to_the_bound_provider_plan() {
        var lowerer = new BmfCpuTranscodeLowerer();
        for (String[] unit : List.of(
                new String[]{"decode", "video.decode"},
                new String[]{"composite", "render.composite"},
                new String[]{"encode", "render.output"},
                new String[]{"transcode", "media.transcode"})) {
            var plan = lowerer.lower(task(unit[0], unit[1]),
                    StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING));
            assertThat(plan.operation()).isEqualTo(BmfOperation.ofOperationKey(unit[0]));
            assertThat(plan.executableTaskId()).isEqualTo(TASK_ID);
            assertThat(plan.inputId()).isEqualTo(INPUT_ID);
            assertThat(plan.outputId()).isEqualTo(OUTPUT_ID);
            assertThat(plan.sourceWindow()).isEmpty();
        }
    }

    @Test
    void decode_carries_the_authored_source_window_and_output_sample_rate() {
        var unit = task("decode", "video.decode");
        var unitMock = unit.memberships().getFirst().physicalPlanUnit();
        when(unitMock.temporalWindow()).thenReturn(new RenderSampleWindow(
                MediaTime.ofMillis(1500), MediaTime.ofMillis(4000), FrameRate.of(25, 1)));
        var plan = new BmfCpuTranscodeLowerer().lower(unit,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING));
        assertThat(plan.sourceWindow()).contains(new BmfCpuTranscodePlan.SourceWindow(
                MediaTime.ofMillis(1500), MediaTime.ofMillis(2500), Optional.of(FrameRate.of(25, 1))));
    }

    @Test
    void non_decode_units_reject_authored_windows() {
        var unit = task("encode", "render.output");
        when(unit.memberships().getFirst().physicalPlanUnit().temporalWindow())
                .thenReturn(new RenderSampleWindow(
                        MediaTime.ZERO, MediaTime.ofMillis(1000), FrameRate.of(25, 1)));
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(unit,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    @Test
    void composite_rejects_timed_text_inputs() {
        var unit = task("composite", "render.composite");
        var input = mock(InputBinding.class);
        when(input.dependencyVariant()).thenReturn(mock(RenderDependency.CompositeInput.class));
        when(unit.memberships().getFirst().physicalPlanUnit().typedInputs())
                .thenReturn(List.of(input));
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(unit,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    @Test
    void missing_capability_or_unknown_operation_fails_before_runtime() {
        var lowerer = new BmfCpuTranscodeLowerer();
        assertFailure(() -> lowerer.lower(task("raster", "subtitle.rasterize"),
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_OPERATION_NATIVE_LOWERING);
        assertFailure(() -> lowerer.lower(task("encode", "media.transcode"),
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
        var wrongContext = mock(StaticProviderExecutionContext.class);
        when(wrongContext.providerBindingPin()).thenReturn(mock(ProviderBindingPin.class));
        assertFailure(() -> lowerer.lower(task("transcode", "media.transcode"), wrongContext),
                ProviderNativeFailureCode.PROVIDER_BINDING_MISMATCH);
        assertThatThrownBy(() -> lowerer.lower(null,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void video_decode_carries_exact_non_frame_aligned_phase_without_changing_audio_arguments() {
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/python3.9"));
        var start = MediaTime.ofRational(4504, 375);
        var duration = MediaTime.ofRational(5621, 375);
        var picture = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.DECODE, INPUT_ID, OUTPUT_ID,
                Optional.of(new BmfCpuTranscodePlan.SourceWindow(start, duration, Optional.of(FrameRate.of(24, 1)))));
        var video = (ProcessInvocationSpec) adapter.adapt(picture, runtimeContext(TASK_ID)).commands().getFirst().invocationSpec();
        assertThat(video.arguments()).endsWith("decode", "12.010666667", "14.989333333", "320x240", "24/1", "4504/375");
        var sound = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.AUDIO_DECODE, INPUT_ID, OUTPUT_ID,
                Optional.of(new BmfCpuTranscodePlan.SourceWindow(start, duration)));
        var audio = (ProcessInvocationSpec) adapter.adapt(sound, runtimeContext(TASK_ID)).commands().getFirst().invocationSpec();
        assertThat(audio.arguments()).endsWith("audio-decode", "12.010666667", "14.989333333", "320x240");
    }

    @Test
    void adapter_emits_the_versioned_bmf_graph_with_operation_and_source_window() {
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/python3.9"));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.DECODE,
                INPUT_ID, OUTPUT_ID, Optional.of(new BmfCpuTranscodePlan.SourceWindow(
                        MediaTime.ofMillis(1500), MediaTime.ofMillis(2500))));
        var bundle = adapter.adapt(plan, runtimeContext(TASK_ID));
        assertThat(bundle.commands()).hasSize(1);
        var invocation = (ProcessInvocationSpec) bundle.commands().getFirst().invocationSpec();
        assertThat(invocation.executable()).isEqualTo("/usr/bin/python3.9");
        assertThat(invocation.arguments()).containsExactly("-s", "-m",
                BmfGraphEntry.SINGLE.module(),
                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID),
                "platform-provider-output.bin", "decode", "1.5", "2.5", "320x240");
        assertFailure(() -> adapter.adapt(plan,
                runtimeContext(new ExecutableTaskId("b".repeat(64)))),
                ProviderNativeFailureCode.RUNTIME_BINDING_MISMATCH);
        assertThatThrownBy(() -> new BmfCpuRuntimeAdapter(Path.of("python3.9")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void h264_video_graph_converts_samples_and_sets_the_matching_range_before_encoding() throws Exception {
        var program = new String(getClass().getResourceAsStream("/bmf/operators-v1/gbmf_v1/single.py").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        var steps = List.of(
                "def normalize_pixels(video):",
                "ff.ff_filter(video, 'scale', 'iw:ih:out_color_matrix=bt601:out_range=tv')",
                "ff.ff_filter(video, 'format', 'yuv420p')",
                "if operation == 'audio-decode':",
                "ff.encode(None, audio, options).run()",
                "bmf.py_module(normalize_pixels(video), 'picture_activation'",
                "video = normalize_pixels(video)",
                "ff.ff_filter(video, 'setparams', 'range=limited:colorspace=bt470bg')",
                "video.encode(audio, options).run()");
        int previous = -1;
        for (var step : steps) {
            int next = program.indexOf(step, previous + 1);
            assertThat(next).as(step).isGreaterThan(previous);
            previous = next;
        }
    }

    @Test
    void nanosecond_picture_window_passes_the_unquantized_source_phase_and_output_cadence() {
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/python3.9"));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.DECODE,
                INPUT_ID, OUTPUT_ID, Optional.of(new BmfCpuTranscodePlan.SourceWindow(
                        MediaTime.ofRational(6_000_000_001L, 1_000_000_000), MediaTime.ofRational(1, 1),
                        Optional.of(com.example.platform.shared.time.FrameRate.of(24, 1)))));
        var invocation = (ProcessInvocationSpec) adapter.adapt(plan, runtimeContext(TASK_ID))
                .commands().getFirst().invocationSpec();
        assertThat(invocation.arguments()).endsWith("24/1", "6000000001/1000000000");
    }

    @Test
    void audio_decode_supplies_a_whole_sample_at_a_fractional_tail() {
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/python3.9"));
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.AUDIO_DECODE,
                INPUT_ID, OUTPUT_ID, Optional.of(new BmfCpuTranscodePlan.SourceWindow(
                        MediaTime.ofRational(1, 2), MediaTime.ofRational(128_003, 32_000))));
        var invocation = (ProcessInvocationSpec) adapter.adapt(plan, runtimeContext(TASK_ID))
                .commands().getFirst().invocationSpec();
        assertThat(invocation.arguments()).containsExactly("-s", "-m",
                BmfGraphEntry.SINGLE.module(),
                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID),
                "platform-provider-output.bin", "audio-decode", "0.5", "4.000104167", "320x240");
    }

    @Test
    void retimed_decode_passes_only_bounded_rate_and_exact_window_to_the_pinned_program() {
        var python = Path.of("/usr/bin/python3.9");
        var adapter = new BmfCpuRuntimeAdapter(python);
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        var start = MediaTime.ofRational(17, 4);
        var sourceDuration = MediaTime.ofRational(27, 8);
        for (var operation : List.of(BmfOperation.DECODE, BmfOperation.AUDIO_DECODE)) {
            boolean picture = operation == BmfOperation.DECODE;
            var window = new BmfCpuTranscodePlan.SourceWindow(start, sourceDuration,
                    picture ? Optional.of(com.example.platform.shared.time.FrameRate.of(24, 1)) : Optional.empty(),
                    3, 2, picture ? Optional.empty() : Optional.of(new RenderSampleWindow.AudioTrim(
                            MediaTime.ofRational(2, 1), MediaTime.ofRational(8, 1))));
            var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, operation,
                    INPUT_ID, OUTPUT_ID, Optional.of(window));
            var command = adapter.adapt(plan, context).commands().getFirst();
            var invocation = (ProcessInvocationSpec) command.invocationSpec();
            if (picture) assertThat(invocation.arguments()).endsWith("24/1", "17/4", "3/2");
            else assertThat(invocation.arguments()).endsWith("3/2", "17/4", "9/4", "2/1", "8/1");
            assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                    rejection -> assertThat(rejection.failure().message()).contains("input count"));
            var modified = new java.util.ArrayList<>(invocation.arguments());
            modified.set(picture ? 11 : 9, "5/1");
            var outOfRange = new ExecutionCommand(TASK_ID, context.providerBindingPin(),
                    context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0,
                    ProcessInvocationSpec.of(python.toString(), modified));
            assertThat(resolver.resolve(outOfRange, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                    rejection -> assertThat(rejection.failure().message()).contains("bounded forward rate"));
            if (!picture) {
                // The span ends at 61/8 in source time, even when the authored trim ends at 8.
                for (var boundary : java.util.Map.of(12, List.of("5/1", "-1/1"),
                        13, List.of("7/1", "8/1extra")).entrySet()) {
                    for (String token : boundary.getValue()) {
                        var invalid = new java.util.ArrayList<>(invocation.arguments());
                        invalid.set(boundary.getKey(), token);
                        var rejected = new ExecutionCommand(TASK_ID, context.providerBindingPin(),
                                context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0,
                                ProcessInvocationSpec.of(python.toString(), invalid));
                        assertThat(resolver.resolve(rejected, List.of()))
                                .isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                                        rejection -> assertThat(rejection.failure().message()).contains("bounded forward rate"));
                    }
                }
            }
        }
    }

    @Test
    void sandbox_accepts_only_bounded_raster_arguments_and_intermediate_planes() {
        var python = Path.of("/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        for (String raster : List.of("321x240", "1920x1920", "320x240:flags=neighbor")) {
            var invocation = ProcessInvocationSpec.of(python.toString(),
                    List.of("-s", "-m", BmfGraphEntry.SINGLE.module(),
                            BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID),
                            "platform-provider-output.bin", "decode", "0", "2", raster));
            var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(),
                    context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0, invocation);
            assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                    rejection -> assertThat(rejection.failure().message()).contains("output raster"));
        }
        for (String rate : List.of("12/1", "12/0", "12/1:flags=neighbor")) {
            var invocation = ProcessInvocationSpec.of(python.toString(),
                    List.of("-s", "-m", BmfGraphEntry.SINGLE.module(),
                            BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID),
                            "platform-provider-output.bin", "encode", "0", "0", "320x240", rate, "2"));
            var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(),
                    context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0, invocation);
            assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                    rejection -> assertThat(rejection.failure().message()).contains(
                            rate.equals("12/1") ? "input count" : "output timing"));
        }
        var landscape = new RenderRaster(1440, 1080);
        assertThat(BmfCpuTranscodePlan.VideoPlacement.fitsIntermediateRaster(landscape, 10, 0.25, 0)).isTrue();
        assertThat(BmfCpuTranscodePlan.VideoPlacement.fitsIntermediateRaster(landscape, 10, 0.25, 45)).isFalse();
    }

    @Test
    void sandbox_admits_only_bounded_paired_position_samples_for_video() {
        var python = Path.of("/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        String placement = ",0,2,1,0,0,0,0,1,1,0,0,1,0,1,1,0;1;1;0;0;0;0;0;2;0,";
        for (String token : List.of("0;-100000;0|3/2;200000;250000", "0;0;0|1/2;16000001;0", "1/2;0;0|1/2;0;0",
                "1/2;-1;0|3/1;0;0", "1/2;floor(0);0|1/1;0;0")) {
            for (String kind : List.of("V", "A")) {
                var invocation = ProcessInvocationSpec.of(python.toString(),
                        List.of("-s", "-m", BmfGraphEntry.MULTITRACK.module(), "1",
                                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID), "platform-provider-output.bin",
                                "2", "24/1", "320x240", kind + placement + token));
                var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(), context.platformExecutionAttemptId(),
                        context.platformOwnershipGeneration(), 0, invocation);
                boolean validVideo = kind.equals("V") && token.equals("0;-100000;0|3/2;200000;250000");
                assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                        rejection -> assertThat(rejection.failure().message()).contains(
                                validVideo ? "input count does not match the materialized inputs" : "placement is invalid"));
            }
        }
    }

    @Test
    void sandbox_admits_only_nonzero_bounded_integer_picture_blur_radius() {
        var python = Path.of("/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        String placement = ",0,2,1,0,0,0,0,1,1,0,0,1,0,1,1,0;1;1;0;0;0;1;0;2;0;";
        var valid = List.of("blur=1", "blur=32");
        for (String token : List.of("blur=1", "blur=32", "blur=33", "blur=0", "blur=08", "blur=1.5", "blur=8;blur=8")) {
            for (String kind : List.of("V", "A")) {
                var invocation = ProcessInvocationSpec.of(python.toString(),
                        List.of("-s", "-m", BmfGraphEntry.MULTITRACK.module(), "1",
                                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID), "platform-provider-output.bin",
                                "2", "24/1", "320x240", kind + placement + token));
                var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(), context.platformExecutionAttemptId(),
                        context.platformOwnershipGeneration(), 0, invocation);
                assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                        rejection -> assertThat(rejection.failure().message()).contains(kind.equals("V") && valid.contains(token)
                                ? "input count does not match the materialized inputs" : "placement is invalid"));
            }
        }
    }

    @Test
    void sandbox_allows_only_wipe_timing_matching_its_bounded_video_placement() {
        var python = Path.of("/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        String placement = ",0,2,1,0,0,0,0,1,1,0,0,1,0,1,1,0;1;1;0;0;0;0;0.5;3;1;";
        var valid = List.of("wipe=0|2/1|1/2|3/1|1/1|0", "wipe=0|2/1|1/2|3/1|0|1/1",
                "wipe=0|2/1|1/2|3/1|1/1|1/1");
        var tokens = new java.util.ArrayList<>(valid);
        tokens.addAll(List.of("wipe=0|2/1|0|3/1|1/1|0", "wipe=0|2/1|1/2|3/1|1/0|0",
                "wipe=0|2/1|1/2|3/1|2/1|0", "wipe=0|2/1|1/2|3/1|1/1|1/1:other=1",
                "wipe=0|2/1|1/2|3/1|0|0", "wipe=0|2/1|1/2|3/1|1/1|9/4"));
        for (String token : tokens) {
            for (String kind : List.of("V", "A")) {
                var invocation = ProcessInvocationSpec.of(python.toString(),
                        List.of("-s", "-m", BmfGraphEntry.MULTITRACK.module(), "1",
                                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID), "platform-provider-output.bin",
                                "2", "24/1", "320x240", kind + placement + token));
                var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(),
                        context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0, invocation);
                assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                        rejection -> assertThat(rejection.failure().message()).contains(kind.equals("V") && valid.contains(token)
                                ? "input count does not match the materialized inputs" : "placement is invalid"));
            }
        }
    }

    @Test
    void contiguous_multi_input_composite_lowers_to_a_concatenated_plan() {
        var task = compositeTask(new int[][]{{0, 2000}, {2000, 3000}}, 0, 3000);
        var plan = new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING));
        assertThat(plan.operation()).isEqualTo(BmfOperation.COMPOSITE);
        assertThat(plan.compositeInputs()).hasSize(2);
        assertThat(plan.compositeDuration()).contains(MediaTime.ofMillis(3000));
        assertThat(plan.compositeFrameRate()).contains(FrameRate.of(24, 1));
        assertThat(plan.compositeInputs().getFirst().start()).isEqualTo(MediaTime.ZERO);
        assertThat(plan.compositeInputs().getLast().end()).isEqualTo(MediaTime.ofMillis(3000));
    }

    @Test
    void single_timed_composite_input_keeps_the_single_input_graph() {
        var task = compositeTask(new int[][]{{0, 2000}}, 0, 2000);
        var plan = new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING));
        assertThat(plan.compositeInputs()).isEmpty();
        assertThat(plan.compositeDuration()).isEmpty();
        assertThat(plan.inputId()).isEqualTo(new ExecutionInputId("in-0"));
    }

    @Test
    void composite_with_a_timeline_gap_is_rejected() {
        var task = compositeTask(new int[][]{{0, 2000}, {2500, 3000}}, 0, 3000);
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    @Test
    void composite_with_overlapping_inputs_is_rejected() {
        var task = compositeTask(new int[][]{{0, 2000}, {1500, 3000}}, 0, 3000);
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    @Test
    void composite_with_a_timed_text_input_is_rejected() {
        var task = compositeTask(new int[][]{{0, 2000}, {2000, 3000}}, 0, 3000);
        var unit = task.memberships().getFirst().physicalPlanUnit();
        var text = mock(InputBinding.class);
        when(text.inputId()).thenReturn(new ExecutionInputId("text-0"));
        when(text.dependencyVariant()).thenReturn(mock(RenderDependency.CompositeInput.class));
        var original = unit.typedInputs();
        when(unit.typedInputs()).thenReturn(List.of(original.getFirst(), text));
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    @Test
    void adapter_emits_the_multi_input_concat_graph() {
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/" + "python3.9"));
        var second = new ExecutionInputId("in-1");
        var plan = new BmfCpuTranscodePlan(TASK_ID, BmfCpuProvider.BINDING, BmfOperation.COMPOSITE,
                INPUT_ID, OUTPUT_ID, Optional.empty(),
                List.of(new BmfCpuTranscodePlan.TimedInput(INPUT_ID, MediaTime.ZERO, MediaTime.ofMillis(2000)),
                        new BmfCpuTranscodePlan.TimedInput(second, MediaTime.ofMillis(2000), MediaTime.ofMillis(3000))),
                Optional.of(MediaTime.ofMillis(3000)), Optional.of(FrameRate.of(24, 1)),
                com.example.platform.render.domain.renderplan.RenderRaster.DEFAULT);
        var bundle = adapter.adapt(plan, runtimeContext(TASK_ID));
        var invocation = (ProcessInvocationSpec) bundle.commands().getFirst().invocationSpec();
        assertThat(invocation.arguments()).containsExactly("-s", "-m",
                BmfGraphEntry.CONCAT.module(), "2",
                BmfCpuRuntimeAdapter.materializedInputToken(INPUT_ID),
                BmfCpuRuntimeAdapter.materializedInputToken(second),
                "platform-provider-output.bin", "3", "24/1", "320x240", "2/1", "3/1");
    }

    @Test
    void concat_cut_boundaries_must_increase_and_cover_the_declared_extent() {
        var python = Path.of("/usr/bin/python3.9");
        var resolver = new BmfSandboxExecutionPolicyResolver(python, Path.of("/runtime"),
                BmfSandboxWorkspace.under(Path.of("/workspace")), Duration.ofSeconds(1), 1024,
                SandboxRuntimeCapabilities.unavailable("test"));
        var context = runtimeContext(TASK_ID);
        for (var ends : List.of(List.of("2/1", "2/1"), List.of("1/0", "3/1"),
                List.of("1/1", "5/2"), List.of("1/1001", "3/1"))) {
            var invocation = ProcessInvocationSpec.of(python.toString(), List.of("-s", "-m",
                    BmfGraphEntry.CONCAT.module(), "2", "input-a", "input-b",
                    "platform-provider-output.bin", "3", "24/1", "320x240", ends.getFirst(), ends.getLast()));
            var command = new ExecutionCommand(TASK_ID, context.providerBindingPin(), context.platformExecutionAttemptId(),
                    context.platformOwnershipGeneration(), 0, invocation);
            assertThat(resolver.resolve(command, List.of())).isInstanceOfSatisfying(SandboxResolution.Rejected.class,
                    rejection -> assertThat(rejection.failure().message()).contains(ends.getFirst().equals("1/1001")
                            ? "input count does not match" : "cut boundaries"));
        }
    }

    @Test
    void multitrack_lowers_overlapping_video_and_audio_with_extent_relative_placement() {
        var task = compositeTask(new int[][]{{1500, 3500}, {1000, 3000}, {1000, 2500}, {2000, 3000}},
                1000, 4000);
        var unit = task.memberships().getFirst().physicalPlanUnit();
        when(unit.operationKey()).thenReturn("multitrack-composite");
        when(unit.capabilityRequirementRefs()).thenReturn(List.of(new CapabilityRequirementRef(
                CapabilityRequirement.of(CapabilityId.of("render.multitrack-composite"), RANGE))));
        var tracks = unit.typedInputs();
        var timeline = List.of(
                RenderDependency.TimedTrackInput.video(MediaTime.ofMillis(1500), MediaTime.ofMillis(3500), 1,
                        com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY,
                        com.example.platform.render.domain.renderplan.VideoEffectSpec.IDENTITY,
                        MediaTime.ofMillis(1000), MediaTime.ofMillis(4000),
                        Optional.of(new RenderDependency.Dissolve(
                                "fade", "lower", "upper", MediaTime.ofMillis(1250)))),
                new RenderDependency.TimedTrackInput(MediaTime.ofMillis(1000), MediaTime.ofMillis(3000), 0, false),
                new RenderDependency.TimedTrackInput(MediaTime.ofMillis(1000), MediaTime.ofMillis(2500), 2, true),
                new RenderDependency.TimedTrackInput(MediaTime.ofMillis(2000), MediaTime.ofMillis(3000), 3, true));
        for (int index = 0; index < tracks.size(); index++) {
            when(tracks.get(index).dependencyVariant()).thenReturn(timeline.get(index));
        }
        var plan = new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING));
        var adapter = new BmfCpuRuntimeAdapter(Path.of("/usr/bin/python3.9"));
        var invocation = (ProcessInvocationSpec) adapter.adapt(plan, runtimeContext(TASK_ID))
                .commands().getFirst().invocationSpec();
        assertThat(invocation.arguments()).containsExactly("-s", "-m", BmfGraphEntry.MULTITRACK.module(),
                "4", "@platform-materialized-input:in-1", "@platform-materialized-input:in-0",
                "@platform-materialized-input:in-2", "@platform-materialized-input:in-3",
                "platform-provider-output.bin", "3", "24/1", "320x240",
                "V,0,2,1.0,0,0.0,0.0,0.0,1.0,1.0,0.0,0.0,1.0,0.0,1.0,1.0,0.0;1.0;1.0;0;0.0;0.0;1;0;2;0",
                "V,0.5,2.5,1.0,0,0.0,0.0,0.0,1.0,1.0,0.0,0.0,1.0,0.0,1.0,1.0,0.0;1.0;1.0;0;0.0;0.0;1;0.5;3;1.25",
                "A,0,1.5,1.0,0,0.0,0.0,0.0,1.0,1.0,0.0,0.0,1.0,0.0,1.0,1.0,0.0;1.0;1.0;0;0.0;0.0;1;0;1.5;0",
                "A,1,2,1.0,0,0.0,0.0,0.0,1.0,1.0,0.0,0.0,1.0,0.0,1.0,1.0,0.0;1.0;1.0;0;0.0;0.0;1;0;1;0");
        when(tracks.get(0).dependencyVariant()).thenReturn(new RenderDependency.TimedTrackInput(
                MediaTime.ofMillis(1500), MediaTime.ofMillis(3500), 0, false));
        assertFailure(() -> new BmfCpuTranscodeLowerer().lower(task,
                StaticProviderExecutionContext.fromBinding(BmfCpuProvider.BINDING)),
                ProviderNativeFailureCode.UNSUPPORTED_EXECUTABLE_TASK_SEMANTICS);
    }

    private static ExecutableTask compositeTask(int[][] intervals, int extentStartMillis,
            int extentEndMillis) {
        var task = mock(ExecutableTask.class);
        var membership = mock(ExecutableTaskMembership.class);
        var unit = mock(PhysicalPlanUnit.class);
        when(task.id()).thenReturn(TASK_ID);
        when(task.providerBindingPin()).thenReturn(BmfCpuProvider.BINDING);
        when(task.memberships()).thenReturn(List.of(membership));
        when(membership.physicalPlanUnit()).thenReturn(unit);
        when(unit.operationKey()).thenReturn("composite");
        when(unit.propagatedExtent()).thenReturn(new RenderExtent(
                MediaTime.ofMillis(extentStartMillis), MediaTime.ofMillis(extentEndMillis), FrameRate.of(24, 1)));
        when(unit.capabilityRequirementRefs()).thenReturn(List.of(
                new CapabilityRequirementRef(CapabilityRequirement.of(
                        CapabilityId.of("render.composite"), RANGE))));
        when(unit.executionIntentRefs()).thenReturn(List.of());
        var inputs = new java.util.ArrayList<InputBinding>();
        var runtimeInputs = new java.util.ArrayList<com.example.platform.execution.taskgraph.ExecutableInputProjection>();
        for (int index = 0; index < intervals.length; index++) {
            var id = new ExecutionInputId("in-" + index);
            var binding = mock(InputBinding.class);
            when(binding.inputId()).thenReturn(id);
            when(binding.dependencyVariant()).thenReturn(new RenderDependency.TimedCompositeInput(
                    MediaTime.ofMillis(intervals[index][0]), MediaTime.ofMillis(intervals[index][1])));
            inputs.add(binding);
            var runtime = mock(com.example.platform.execution.taskgraph.ExecutableInputProjection.class);
            when(runtime.inputId()).thenReturn(id);
            runtimeInputs.add(runtime);
        }
        when(unit.typedInputs()).thenReturn(List.copyOf(inputs));
        when(unit.typedOutputs()).thenReturn(List.of(mock(OutputDeclaration.class)));
        when(task.requiredRuntimeInputs()).thenReturn(List.copyOf(runtimeInputs));
        when(task.authoritativeOutputIds()).thenReturn(List.of(OUTPUT_ID));
        return task;
    }

    private static ExecutableTask task(String operation, String capabilityId) {
        var task = mock(ExecutableTask.class);
        var membership = mock(ExecutableTaskMembership.class);
        var unit = mock(PhysicalPlanUnit.class);
        var input = mock(ExecutableInputProjection.class);
        when(task.id()).thenReturn(TASK_ID);
        when(task.providerBindingPin()).thenReturn(BmfCpuProvider.BINDING);
        when(task.memberships()).thenReturn(List.of(membership));
        when(membership.physicalPlanUnit()).thenReturn(unit);
        when(unit.operationKey()).thenReturn(operation);
        when(unit.capabilityRequirementRefs()).thenReturn(List.of(
                new CapabilityRequirementRef(CapabilityRequirement.of(
                        CapabilityId.of(capabilityId), RANGE))));
        when(unit.executionIntentRefs()).thenReturn(List.of());
        when(unit.typedInputs()).thenReturn(List.of(mock(InputBinding.class)));
        when(unit.typedOutputs()).thenReturn(List.of(mock(OutputDeclaration.class)));
        when(task.requiredRuntimeInputs()).thenReturn(List.of(input));
        when(input.inputId()).thenReturn(INPUT_ID);
        when(task.authoritativeOutputIds()).thenReturn(List.of(OUTPUT_ID));
        return task;
    }

    private static RuntimeExecutionContext runtimeContext(ExecutableTaskId taskId) {
        return new RuntimeExecutionContext(taskId, BmfCpuProvider.BINDING,
                ExecutionAttemptId.of("attempt-bmf"), ExecutionOwnershipGeneration.first());
    }

    private static void assertFailure(Runnable call, ProviderNativeFailureCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(
                ProviderNativeExecutionFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
