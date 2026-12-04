package com.example.platform.bmf;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.render.domain.renderplan.RenderDependency.WipeDirection;
import com.example.platform.render.domain.renderplan.RenderDependency.WipeCurve;
import com.example.platform.render.domain.renderplan.RenderDependency;
import com.example.platform.execution.domain.ExecutionInputId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.workerfabric.domain.providernative.ExecutionCommand;
import com.example.platform.workerfabric.domain.providernative.ProcessInvocationSpec;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeExecutionFailure;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeFailureCode;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeOutputFiles;
import com.example.platform.workerfabric.domain.providernative.RuntimeAdapter;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionBundle;
import com.example.platform.workerfabric.domain.providernative.RuntimeExecutionContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Invokes the versioned BMF Graph program through the worker's typed process boundary.
 *
 * <p>The program is a decode → optional authored source trim → encode pipeline. It is kept with
 * the provider source so a deployed Worker runs exactly the graph verified by this build. The
 * Python runtime and BMF libraries are separately pinned worker dependencies.
 */
public final class BmfCpuRuntimeAdapter implements RuntimeAdapter<BmfCpuTranscodePlan> {
    private static final String INPUT_PREFIX = "@platform-materialized-input:";

    private static String fxToken(BmfCpuTranscodePlan.TimedInput input) {
        var e = input.effect();
        return e.brightness() + ";" + e.contrast() + ";" + e.saturation() + ";"
                + (e.grayscale() ? "1" : "0") + ";" + e.fadeInSeconds() + ";"
                + e.fadeOutSeconds() + ";" + (e.enabled() ? "1" : "0") + ";"
                + seconds(input.elapsed()) + ";" + seconds(input.authoredDuration()) + ";"
                + seconds(input.dissolveDuration()) + input.opacityKeys().map(k -> k.multiKey() ? ";opacity=" + k.samples().canonicalSamples() : ";" + k.firstTime().toString()
                        + ";" + k.firstValue() + ";" + k.lastTime().subtract(k.firstTime()).toString() + ";" + k.lastValue()).orElse("")
                + (input.wipeDirection() != null || input.outgoingWipeDuration().ticks() > 0
                    ? ";wipe=" + input.start() + "|" + input.end() + "|" + input.elapsed()
                        + "|" + input.authoredDuration()
                        + "|" + (input.wipeDirection() != null ? input.dissolveDuration() : MediaTime.ZERO)
                        + "|" + input.outgoingWipeDuration() + wipeDirectionSuffix(input) : "")
                + e.mask().map(m -> ";mask=" + m.samples() + "|" + input.start() + "|" + input.end() + "|" + input.elapsed()).orElse("")
                + (e.blurRadiusPixels() == 0 ? "" : ";blur=" + e.blurRadiusPixels())
                + e.animation().map(a -> ";motion=" + a.samples() + "!" + input.start() + "!" + input.end() + "!"
                        + input.elapsed() + "!" + input.authoredDuration() + "!" + (long)input.transform().pivotXMicros() + "!" + (long)input.transform().pivotYMicros()).orElse("");
    }

    private final Path python;
    private final long reverseWorkspaceBytes;

    public BmfCpuRuntimeAdapter(Path python) {
        this(python, BmfReversePictureWorkspace.DEFAULT_BYTES);
    }

    BmfCpuRuntimeAdapter(Path python, long reverseWorkspaceBytes) {
        this.reverseWorkspaceBytes = BmfReversePictureWorkspace.requireLimit(reverseWorkspaceBytes);
        Objects.requireNonNull(python, "python");
        if (!python.isAbsolute() || !python.equals(python.normalize())) {
            throw new IllegalArgumentException("BMF Python must be an absolute normalized path");
        }
        this.python = python;
    }

    @Override
    public RuntimeExecutionBundle adapt(BmfCpuTranscodePlan plan, RuntimeExecutionContext context) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(context, "context");
        if (!plan.executableTaskId().equals(context.executableTaskId())
                || !plan.providerBindingPin().equals(context.providerBindingPin())) {
            throw new ProviderNativeExecutionFailure(ProviderNativeFailureCode.RUNTIME_BINDING_MISMATCH,
                    "BMF runtime requires the exact task and provider binding");
        }
        var window = plan.sourceWindow();
        var invocation = plan.compositeInputs().isEmpty()
                ? singleInvocation(plan, window)
                : compositeInvocation(plan);
        var command = new ExecutionCommand(context.executableTaskId(), context.providerBindingPin(),
                context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), 0, invocation);
        return new RuntimeExecutionBundle(context.executableTaskId(), context.providerBindingPin(),
                context.platformExecutionAttemptId(), context.platformOwnershipGeneration(), List.of(command));
    }

    private ProcessInvocationSpec singleInvocation(BmfCpuTranscodePlan plan, java.util.Optional<BmfCpuTranscodePlan.SourceWindow> window) {
        if (plan.representation() != null) {
            var profile = plan.representation();
            return ProcessInvocationSpec.of(python.toString(),List.of("-s","-m",BmfGraphEntry.REPRESENTATION.module(),
                    materializedInputToken(plan.inputId()),ProviderNativeOutputFiles.RENDER_OUTPUT,
                    plan.operation().operationKey(),"0","0",rasterToken(plan),Integer.toString(profile.rotation()),
                    profile.purpose().name(),profile.inputMatrix(),profile.inputRange()));
        }
        var arguments = new java.util.ArrayList<>(List.of("-s", "-m", BmfGraphEntry.SINGLE.module(),
                materializedInputToken(plan.inputId()), ProviderNativeOutputFiles.RENDER_OUTPUT,
                plan.operation().operationKey(), window.map(value -> seconds(value.start())).orElse("0"),
                window.map(value -> plan.operation() == BmfOperation.AUDIO_DECODE
                        ? coveredAudioDuration(value.outputDuration()) : seconds(value.outputDuration())).orElse("0"),
                rasterToken(plan)));
        var temporal = window.filter(value -> value.reversed() || value.holdDuration().isPresent());
        if (temporal.isPresent()) {
            var sample = temporal.orElseThrow();
            if (sample.holdDuration().isPresent()) {
                arguments.addAll(List.of("hold", frameRateToken(sample), sample.start().toString(),
                        sample.outputDuration().toString()));
            } else if (plan.operation() == BmfOperation.DECODE) {
                arguments.addAll(List.of("reverse", frameRateToken(sample), sample.start().add(sample.duration()).toString(),
                        rateToken(sample), sample.outputDuration().toString()));
                arguments.addAll(BmfReversePictureWorkspace.tokens(reverseWorkspaceBytes));
            } else {
                var trim = sample.audioTrim().orElseThrow();
                arguments.addAll(List.of("reverse", sample.start().add(sample.duration()).toString(),
                        rateToken(sample), sample.outputDuration().toString(), trim.start().toString(), trim.end().toString()));
            }
        } else if (plan.operation() == BmfOperation.DECODE && window.flatMap(BmfCpuTranscodePlan.SourceWindow::pictureRate).isPresent()) {
            var sample = window.orElseThrow();
            var rate = sample.pictureRate().orElseThrow();
            arguments.add(rate.numerator() + "/" + rate.denominator());
            arguments.add(sample.start().ticks() + "/" + sample.start().timeScale());
            if (sample.retimed()) arguments.add(rateToken(sample));
        } else if (plan.operation() == BmfOperation.AUDIO_DECODE
                && window.filter(BmfCpuTranscodePlan.SourceWindow::retimed).isPresent()) {
            var sample = window.orElseThrow();
            arguments.add(rateToken(sample));
            arguments.add(sample.start().ticks() + "/" + sample.start().timeScale());
            var exact = sample.outputDuration();
            arguments.add(exact.ticks() + "/" + exact.timeScale());
            var trim = sample.audioTrim().orElseThrow();
            arguments.add(trim.start().ticks() + "/" + trim.start().timeScale());
            arguments.add(trim.end().ticks() + "/" + trim.end().timeScale());
        } else if (plan.compositeFrameRate().isPresent()) {
            var rate = plan.compositeFrameRate().orElseThrow();
            arguments.add(rate.numerator() + "/" + rate.denominator());
            arguments.add(seconds(plan.compositeDuration().orElseThrow()));
        }
        if (plan.pictureProcessing()!=null) arguments.add("picture-v1="+plan.pictureProcessing().canonical());
        return ProcessInvocationSpec.of(python.toString(), arguments);
    }

    private static String frameRateToken(BmfCpuTranscodePlan.SourceWindow sample) {
        var rate = sample.pictureRate().orElseThrow();
        return rate.numerator() + "/" + rate.denominator();
    }

    private static String rateToken(BmfCpuTranscodePlan.SourceWindow sample) {
        return sample.speedNumerator() + "/" + sample.speedDenominator();
    }

    private ProcessInvocationSpec compositeInvocation(BmfCpuTranscodePlan plan) {
        var arguments = new java.util.ArrayList<String>();
        arguments.add("-s");
        arguments.add("-m");
        boolean multitrack = plan.operation() == BmfOperation.MULTITRACK_COMPOSITE;
        arguments.add(multitrack ? BmfGraphEntry.MULTITRACK.module() : BmfGraphEntry.CONCAT.module());
        arguments.add(Integer.toString(plan.compositeInputs().size()));
        for (var input : plan.compositeInputs()) {
            arguments.add(materializedInputToken(input.inputId()));
        }
        arguments.add(ProviderNativeOutputFiles.RENDER_OUTPUT);
        arguments.add(seconds(plan.compositeDuration().orElseThrow()));
        var rate = plan.compositeFrameRate().orElseThrow();
        arguments.add(rate.numerator() + "/" + rate.denominator());
        arguments.add(rasterToken(plan));
        if (multitrack) {
            for (var input : plan.compositeInputs()) {
                var t = input.transform();
                arguments.add((input.audio() ? "A" : "V") + "," + seconds(input.start()) + ","
                        + seconds(input.end()) + "," + input.gain() + ","
                        + (input.mute() ? "1" : "0") + "," + input.balance() + ","
                        + t.x() + "," + t.y() + "," + t.scaleX() + ","
                        + t.scaleY() + "," + t.degrees() + "," + t.cropToken() + ","
                        + t.opacity() + "," + fxToken(input) + t.spatialToken()
                        + (input.effect().layer().equals(PictureLayer.NORMAL) ? "" : ";layer=" + input.effect().layer().samples()
                                + "!" + input.start() + "!" + input.end() + "!" + input.elapsed() + "!" + input.authoredDuration()
                                + "!" + (long)input.transform().pivotXMicros() + "!" + (long)input.transform().pivotYMicros())
                        + input.positionKeys().map(p -> "," + p.canonicalSamples())
                                .orElse(input.scaleKeys().isPresent() ? "," : "")
                        + input.scaleKeys().map(k -> "," + input.start() + "~" + input.end() + "~" + input.elapsed()
                                + "~" + input.authoredDuration() + "~" + k.canonicalSamples()).orElse("")
                        + audioEnvelopeToken(input));
            }
        }
        if (!multitrack) {
            for (var input : plan.compositeInputs()) arguments.add(input.end().toString());
        }
        for (var cue : plan.subtitles()) {
            arguments.add(cue.firstFrame() + "," + cue.endFrame() + "," + cue.start() + "," + cue.elapsed() + ","
                    + cue.samples() + "," + cue.recipe().width() + "," + cue.recipe().fontSize() + ","
                    + java.util.Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(cue.recipe().text().getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "," + cue.recipe().fontProfile()
                            + cue.encodedStyleSuffix());
        }
        return ProcessInvocationSpec.of(python.toString(), List.copyOf(arguments));
    }

    private static String audioEnvelopeToken(BmfCpuTranscodePlan.TimedInput input) {
        if (input.gainKeys().isEmpty() && !input.fades().active()) return "";
        return "," + input.start() + "~" + input.elapsed() + "~" + input.authoredDuration() + "~"
                + input.gainKeys().map(RenderDependency.GainRamp::canonicalSamples).orElse("")
                + (input.fades().active() ? "~" + input.fades().in() + "~" + input.fades().out() : "")
                + (input.fades().hasCrossfade() ? "~" + input.fades().crossfadeIn() + "~" + input.fades().crossfadeOut() : "");
    }

    private static String rasterToken(BmfCpuTranscodePlan plan) {
        return plan.raster().width() + "x" + plan.raster().height();
    }

    public static String materializedInputToken(ExecutionInputId inputId) {
        return INPUT_PREFIX + Objects.requireNonNull(inputId, "inputId").value();
    }

    private static String coveredAudioDuration(MediaTime time) {
        var rate = BigDecimal.valueOf(48_000);
        // Audio intermediates supply whole samples through the fractional end.
        // The composite stage still limits output to samples inside the extent.
        return BigDecimal.valueOf(time.ticks()).multiply(rate)
                .divide(BigDecimal.valueOf(time.timeScale()), 0, RoundingMode.CEILING)
                .divide(rate, 9, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }

    private static String wipeDirectionSuffix(BmfCpuTranscodePlan.TimedInput input) {
        String incoming = wipeDirectionToken(input.wipeDirection());
        String outgoing = wipeDirectionToken(input.outgoingWipeDirection());
        boolean smoothIn = input.wipeCurve() == WipeCurve.SMOOTHSTEP;
        boolean smoothOut = input.outgoingWipeCurve() == WipeCurve.SMOOTHSTEP;
        String axes = "|" + incoming + "|" + outgoing;
        if (smoothIn || smoothOut) return axes + (smoothIn ? "|S" : "|L") + (smoothOut ? "|S" : "|L");
        return incoming.equals("L") && outgoing.equals("L") ? "" : axes;
    }

    private static String wipeDirectionToken(WipeDirection direction) {
        return switch (direction) {
            case null -> "L";
            case LEFT_TO_RIGHT -> "L";
            case RIGHT_TO_LEFT -> "R";
            case TOP_TO_BOTTOM -> "T";
            case BOTTOM_TO_TOP -> "B";
            case PUSH_LEFT -> "A";
            case PUSH_RIGHT -> "D";
            case PUSH_UP -> "U";
            case PUSH_DOWN -> "V";
        };
    }

    static String seconds(MediaTime time) {
        Objects.requireNonNull(time, "time");
        return BigDecimal.valueOf(time.ticks())
                .divide(BigDecimal.valueOf(time.timeScale()), 9, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }
}
