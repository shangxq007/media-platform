package com.example.platform.bmf;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.effect.SourceEdgeMask;

import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.AnimationRaster;
import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.BlockRasterRecipe;
import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.FadeRaster;
import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.DecorationRaster;
import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement.RasterRange;
import com.example.platform.render.domain.renderplan.RenderDependency;
import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.sandbox.DeviceExposurePolicy;
import com.example.platform.sandbox.EnvironmentPolicy;
import com.example.platform.sandbox.FilesystemPolicy;
import com.example.platform.sandbox.NetworkPolicy;
import com.example.platform.sandbox.PrivilegePolicy;
import com.example.platform.sandbox.ProcessRequirement;
import com.example.platform.sandbox.ResourceEnforcementLimits;
import com.example.platform.sandbox.SandboxExecutionRequirement;
import com.example.platform.sandbox.SandboxExecutionResolver;
import com.example.platform.sandbox.SandboxFailure;
import com.example.platform.sandbox.SandboxFailureCode;
import com.example.platform.sandbox.SandboxResolution;
import com.example.platform.sandbox.SandboxRuntimeCapabilities;
import com.example.platform.sandbox.SecretExposure;
import com.example.platform.workerfabric.domain.providernative.ExecutionCommand;
import com.example.platform.workerfabric.domain.providernative.ProcessInvocationSpec;
import com.example.platform.workerfabric.domain.providernative.ProviderNativeOutputFiles;
import com.example.platform.workerfabric.domain.providernative.SandboxExecutionPolicyResolver;
import com.example.platform.workerfabric.reuse.MaterializedExecutionInput;
import java.io.Closeable;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Resolves the exact Artifact input and mounts the pinned BMF distribution read-only. */
public final class BmfSandboxExecutionPolicyResolver implements SandboxExecutionPolicyResolver {
    private final Path python;
    private final Path runtimeRoot;
    private final BmfSandboxWorkspace workspace;
    private final Duration timeout;
    private final long captureBytes;
    private final SandboxRuntimeCapabilities capabilities;

    private final BmfStagePlacement policy;

    public BmfSandboxExecutionPolicyResolver(Path python, Path runtimeRoot,
            BmfSandboxWorkspace workspace, Duration timeout, long captureBytes,
            SandboxRuntimeCapabilities capabilities) {
        this(python, runtimeRoot, workspace, timeout, captureBytes, capabilities, BmfStagePlacement.CPU);
    }

    BmfSandboxExecutionPolicyResolver(Path python, Path runtimeRoot,
            BmfSandboxWorkspace workspace, Duration timeout, long captureBytes,
            SandboxRuntimeCapabilities capabilities, BmfStagePlacement policy) {
        this.policy = java.util.Objects.requireNonNull(policy);
        this.python = exact(python, "python");
        this.runtimeRoot = exact(runtimeRoot, "runtimeRoot");
        this.workspace = java.util.Objects.requireNonNull(workspace, "workspace");
        this.timeout = java.util.Objects.requireNonNull(timeout, "timeout");
        this.capabilities = java.util.Objects.requireNonNull(capabilities, "capabilities");
        if (timeout.isZero() || timeout.isNegative() || captureBytes < 1) {
            throw new IllegalArgumentException("BMF runtime limits must be positive");
        }
        this.captureBytes = captureBytes;
    }

    @Override
    public SandboxResolution resolve(ExecutionCommand command,
            List<MaterializedExecutionInput> runtimeLocalInputs) {
        return resolve(command, runtimeLocalInputs, null);
    }

    @Override
    public PreparedResolution prepare(ExecutionCommand command, List<MaterializedExecutionInput> inputs) {
        var prepared = new PreparedInputs();
        try {
            return new PreparedResolution(resolve(command, inputs, prepared), prepared);
        } catch (RuntimeException | Error failure) {
            try { prepared.close(); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private SandboxResolution resolve(ExecutionCommand command,
            List<MaterializedExecutionInput> runtimeLocalInputs, PreparedInputs prepared) {
        if (!(command.invocationSpec() instanceof ProcessInvocationSpec invocation)
                || !invocation.executable().equals(python.toString())
                || invocation.arguments().size() < 4
                || !invocation.arguments().get(0).equals("-s")
                || !invocation.arguments().get(1).equals("-m")) {
            return rejected("BMF requires the exact graph program, materialized inputs and bounded timing");
        }
        var arguments = invocation.arguments();
        String program = arguments.get(2);
        String picture = null;
        if (arguments.getLast().startsWith("picture-v1=")) {
            picture=arguments.getLast();
            if (!BmfGraphEntry.SINGLE.module().equals(program) || arguments.size()<10
                    || !List.of("decode","encode","encode-multitrack").contains(arguments.get(5)))
                return rejected("Picture processing requires a bounded decode or final encoder");
            try {
                var mapping=com.example.platform.execution.planning.PictureProcessing.parse(picture.substring(11));
                if (!picture.equals("picture-v1="+mapping.canonical()) || !"decode".equals(arguments.get(5)) && mapping.display()!=null)
                    return rejected("Invalid normalized picture binding");
            } catch (IllegalArgumentException invalid) { return rejected("Unsupported picture processing"); }
            arguments=arguments.subList(0,arguments.size()-1);
        }
        boolean multitrack = BmfGraphEntry.MULTITRACK.module().equals(program);
        boolean multiInput = multitrack || BmfGraphEntry.CONCAT.module().equals(program);
        List<String> placements = List.of();
        List<SubtitleInput> subtitles = new ArrayList<>();
        List<String> inputTokens;
        String operation;
        String start;
        String duration;
        String rate = null;
        List<String> singleTiming = List.of();
        RenderRaster raster;
        if (multiInput) {
            int count;
            try {
                count = Integer.parseInt(arguments.get(3));
            } catch (NumberFormatException malformed) {
                return rejected("BMF composite input count is invalid");
            }
            if (count < 1 || count > arguments.size() - 8) {
                return rejected("BMF composite input count is out of range");
            }
            int expected = 8 + count + (multitrack ? count : 0);
            boolean exactConcat = !multitrack && arguments.size() == expected + count;
            if ((!multitrack && !exactConcat && arguments.size() != expected)
                    || (multitrack && (arguments.size() < expected || arguments.size() > expected + 16))
                    || !arguments.get(4 + count).equals(ProviderNativeOutputFiles.RENDER_OUTPUT)
                    || !isNonNegativeSeconds(arguments.get(5 + count))
                    || !arguments.get(6 + count).matches("[1-9][0-9]*/[1-9][0-9]*")) {
                return rejected("BMF composite requires the exact program, inputs and timing");
            }
            inputTokens = List.copyOf(arguments.subList(4, 4 + count));
            operation = "composite";
            start = "0";
            duration = arguments.get(5 + count);
            rate = arguments.get(6 + count);
            raster = parseRaster(arguments.get(7 + count));
            if (raster == null) return rejected("BMF output raster is outside the bounded invocation contract");
            if (exactConcat) {
                placements = List.copyOf(arguments.subList(expected, arguments.size()));
                if (!validConcatEnds(placements, duration)) return rejected("BMF concat requires contiguous increasing cut boundaries");
            }
            if (multitrack) {
                placements = List.copyOf(arguments.subList(8 + count, expected));
                if (prepared == null && arguments.size() > expected) {
                    return rejected("BMF subtitle rasters require scoped input preparation");
                }
                for (var block : arguments.subList(expected, arguments.size())) {
                    SubtitleInput subtitle = parseSubtitle(block);
                    if (subtitle == null) return rejected("BMF subtitle recipe is outside the bounded composition contract");
                    subtitles.add(subtitle);
                }
                if (placements.stream().anyMatch(placement -> !validPlacement(placement, duration, raster))) {
                    return rejected("BMF multitrack placement is invalid");
                }
            }
        } else if (BmfGraphEntry.REPRESENTATION.module().equals(program)) {
            if (arguments.size() != 13 || !arguments.get(4).equals(ProviderNativeOutputFiles.RENDER_OUTPUT)
                    || !"source-representation".equals(arguments.get(5)) || !"0".equals(arguments.get(6))
                    || !"0".equals(arguments.get(7)) || !List.of("0","90","180","270").contains(arguments.get(9))
                    || !List.of("EDIT_PROXY_V1","NORMALIZED_MASTER_V1","MONOCHROME_MASTER_V1").contains(arguments.get(10))
                    || !List.of("bt601","bt709").contains(arguments.get(11)) || !List.of("tv","pc").contains(arguments.get(12)))
                return rejected("Invalid pinned source representation");
            raster = parseRaster(arguments.get(8));
            if (raster == null || "EDIT_PROXY_V1".equals(arguments.get(10)) && Math.max(raster.width(),raster.height()) > 480)
                return rejected("Source representation exceeds its output profile");
            inputTokens = List.of(arguments.get(3));
            operation = arguments.get(5);
            start = duration = "0";
            singleTiming = List.copyOf(arguments.subList(9,13));
        } else if (BmfGraphEntry.SINGLE.module().equals(program)) {
            boolean mapped = arguments.size() > 9 && (arguments.get(9).equals("reverse") || arguments.get(9).equals("hold"));
            if ((!mapped && arguments.size() != 9 && arguments.size() != 11
                    && arguments.size() != 12 && arguments.size() != 14)
                    || !arguments.get(4).equals(ProviderNativeOutputFiles.RENDER_OUTPUT)
                    || !isKnownOperation(arguments.get(5))
                    || !isNonNegativeSeconds(arguments.get(6))
                    || !isNonNegativeSeconds(arguments.get(7))) {
                return rejected("BMF requires the exact graph program, one materialized input and a bounded operation");
            }
            inputTokens = List.of(arguments.get(3));
            operation = arguments.get(5);
            start = arguments.get(6);
            duration = arguments.get(7);
            if (mapped) {
                singleTiming = List.copyOf(arguments.subList(9, arguments.size()));
                if (!validMappedTiming(operation, singleTiming)) {
                    return rejected("BMF mapped decode requires an exact bounded reverse or hold window");
                }
            } else if (arguments.size() == 11) {
                String timingRate = arguments.get(9);
                String outputDuration = arguments.get(10);
                if (operation.equals("decode")) {
                    if (!timingRate.matches("[1-9][0-9]{0,18}/[1-9][0-9]{0,18}")
                            || !outputDuration.matches("[0-9]{1,19}/[1-9][0-9]{0,18}")
                            || new java.math.BigDecimal(duration).signum() <= 0) {
                        return rejected("BMF picture sampling requires a nonnegative source phase and positive window");
                    }
                } else if (!(operation.equals("encode") || operation.equals("encode-multitrack"))
                        || !timingRate.matches("[1-9][0-9]*/[1-9][0-9]*")
                        || !isNonNegativeSeconds(outputDuration)
                        || new java.math.BigDecimal(outputDuration).signum() <= 0) {
                    return rejected("BMF output timing requires a final encode, positive rate and duration");
                }
                singleTiming = List.of(timingRate, outputDuration);
            } else if (arguments.size() >= 12) {
                singleTiming = List.copyOf(arguments.subList(9, arguments.size()));
                if (!validRetimedTiming(operation, duration, singleTiming)) {
                    return rejected("BMF retimed decode requires bounded forward rate and exact phase");
                }
            }
            raster = parseRaster(arguments.get(8));
            if (raster == null) return rejected("BMF output raster is outside the bounded invocation contract");
        } else {
            return rejected("BMF requires the exact graph program");
        }
        if (runtimeLocalInputs.size() != inputTokens.size()) {
            return rejected("BMF input count does not match the materialized inputs");
        }
        Map<String, MaterializedExecutionInput> byToken = new java.util.LinkedHashMap<>();
        for (var input : runtimeLocalInputs) {
            byToken.put(BmfCpuRuntimeAdapter.materializedInputToken(input.inputId()), input);
        }
        if (byToken.size() != runtimeLocalInputs.size()
                || new java.util.HashSet<>(inputTokens).size() != inputTokens.size()
                || !byToken.keySet().containsAll(inputTokens)) {
            return rejected("BMF input identity does not match the materialized Artifact");
        }
        // The launcher numbers unique read-only paths. Multiple graph inputs can reuse one Artifact.
        var readOnlyInputs = new TreeSet<Path>(Comparator.comparing(Path::toString));
        readOnlyInputs.add(python);
        readOnlyInputs.add(runtimeRoot);
        for (var token : inputTokens) {
            readOnlyInputs.add(byToken.get(token).materializedArtifact().path().toAbsolutePath().normalize());
        }
        if (!Files.isRegularFile(python) || !Files.isExecutable(python)
                || !Files.isDirectory(runtimeRoot.resolve("output/bmf"))
                || !Files.isRegularFile(runtimeRoot.resolve("output/bmf/lib/libbuiltin_modules.so"))
                || !Files.isDirectory(runtimeRoot.resolve("host-bundle/usr/lib/python3.9"))
                || !Files.isDirectory(runtimeRoot.resolve("host-bundle/usr/lib/python3/dist-packages/numpy"))) {
            return rejected("BMF Python or pinned runtime distribution is unavailable");
        }
        try {
            if (prepared == null) return rejected("BMF graph modules require scoped input preparation");
            if (!BmfCpuProvider.recognizes(command.providerBindingPin(), policy))
                return rejected("BMF stage policy does not match the bound provider profile");
            BmfOperatorBundle bundle = BmfOperatorBundle.load();
            var op = multitrack ? BmfOperation.MULTITRACK_COMPOSITE : BmfOperation.ofOperationKey(operation);
            boolean samplesPicture = multitrack && placements.stream()
                    .anyMatch(item -> item.contains(";motion=") || item.contains(";layer="));
            boolean processesAudio = op == BmfOperation.MULTITRACK_ENCODE
                    || placements.stream().anyMatch(item -> item.startsWith("A,"));
            var device = BmfStagePlacement.cpuEvidence(BmfCpuProvider.HARDWARE_REQUIREMENT.cpuArchitecture());
            var placement = policy.select(
                    BmfStagePlacement.stages(op, samplesPicture, processesAudio), device, bundle.hasNativeSampler());
            System.getLogger(BmfSandboxExecutionPolicyResolver.class.getName()).log(System.Logger.Level.INFO,
                    "BMF_STAGE_PLAN task={0} attempt={1} binding={2} bundle={3} runtime={4} architecture={5} plan={6}",
                    command.executableTaskId(), command.platformExecutionAttemptId(), command.providerBindingPin(),
                    bundle.identity(), BmfCpuProvider.runtimeDigest(command.providerBindingPin(), policy),
                    device.cpuArchitecture(), placement);
            List<Path> subtitlePaths = new ArrayList<>(subtitles.size());
            List<Path> selectionPaths = new ArrayList<>(subtitles.size());
            List<Path> decorationPaths = new ArrayList<>(subtitles.size());
            for (var subtitle : subtitles) {
                var selection = subtitle.fade() == null ? null : subtitle.fade().range();
                Path path = prepared.raster(subtitle.recipe(), raster.width(), selection, false);
                subtitlePaths.add(path);
                readOnlyInputs.add(path);
                Path selected = selection == null ? null : prepared.raster(subtitle.recipe(), raster.width(), selection, true);
                selectionPaths.add(selected);
                if (selected != null) readOnlyInputs.add(selected);
                Path decoration = subtitle.decoration() == null ? null : prepared.decoration(subtitle.decoration(), raster.width());
                decorationPaths.add(decoration);
                if (decoration != null) readOnlyInputs.add(decoration);
            }
            Path operators = prepared.operators(bundle);
            readOnlyInputs.add(operators);
            var mounts = List.copyOf(readOnlyInputs);
            int runtimeIndex = mounts.indexOf(runtimeRoot);
            String sandboxOperators = "/sandbox-inputs/input-" + mounts.indexOf(operators);
            Path sandboxRuntime = Path.of("/sandbox-inputs/input-" + runtimeIndex);
            Path working = workspace.outputStagingRoot().resolve("attempt-"
                    + UUID.nameUUIDFromBytes(command.platformExecutionAttemptId().value()
                            .getBytes(StandardCharsets.UTF_8)));
            List<String> args = new ArrayList<>(List.of("-s", sandboxOperators + "/" + program.replace('.', '/') + ".py"));
            if (multiInput) {
                args.add(Integer.toString(inputTokens.size()));
                for (var token : inputTokens) {
                    Path inputPath = byToken.get(token).materializedArtifact().path().toAbsolutePath().normalize();
                    args.add("/sandbox-inputs/input-" + mounts.indexOf(inputPath));
                }
                args.add(ProviderNativeOutputFiles.RENDER_OUTPUT);
                args.add(duration);
                args.add(rate);
                args.add(raster.width() + "x" + raster.height());
                args.addAll(placements);
                for (int index = 0; index < subtitles.size(); index++) {
                    int mount = mounts.indexOf(subtitlePaths.get(index));
                    var subtitle = subtitles.get(index);
                    String token = subtitle.timing() + ",/sandbox-inputs/input-" + mount;
                    if (subtitle.fade() != null) {
                        token += "," + subtitle.fade().time() + "," + subtitle.fade().duration()
                                + ",/sandbox-inputs/input-" + mounts.indexOf(selectionPaths.get(index));
                    }
                    if (subtitle.decoration() != null) {
                        if (subtitle.fade() == null) token += ",,,";
                        var decoration = subtitle.decoration();
                        token += "," + decoration.firstFrame() + "," + decoration.endFrame()
                                + "," + decoration.offset(subtitle.recipe().width(), raster.width())
                                + ",/sandbox-inputs/input-" + mounts.indexOf(decorationPaths.get(index));
                    }
                    if (subtitle.animation() != null) {
                        if (subtitle.decoration() == null) token += subtitle.fade() == null ? ",,,,,,," : ",,,,";
                        token += "," + subtitle.animation().phaseToken() + ","
                                + (subtitle.decoration() == null ? 0 : subtitle.decoration().size(raster.width()));
                    }
                    args.add(token);
                }
            } else {
                Path inputPath = byToken.get(inputTokens.getFirst())
                        .materializedArtifact().path().toAbsolutePath().normalize();
                args.add("/sandbox-inputs/input-" + mounts.indexOf(inputPath));
                args.add(ProviderNativeOutputFiles.RENDER_OUTPUT);
                args.add(operation);
                args.add(start);
                args.add(duration);
                args.add(raster.width() + "x" + raster.height());
                args.addAll(singleTiming);
                if (picture!=null) args.add(picture);
            }
            var requirement = new SandboxExecutionRequirement(
                    ProcessRequirement.of(Set.of(python.toString()), python.toString(), args, timeout),
                    FilesystemPolicy.exact(readOnlyInputs, workspace.root(),
                            workspace.temporaryRoot(), workspace.outputStagingRoot(), working),
                    NetworkPolicy.none(),
                    EnvironmentPolicy.exact(Map.of(
                            "PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C",
                            "PYTHONHOME", sandboxRuntime.resolve("host-bundle/usr").toString(),
                            "PYTHONPATH", sandboxOperators + ":" + sandboxRuntime.resolve("output/bmf/lib") + ":"
                                    + sandboxRuntime.resolve("output") + ":"
                                    + sandboxRuntime.resolve("host-bundle/usr/lib/python3/dist-packages"),
                            "LD_LIBRARY_PATH", sandboxRuntime.resolve("host-bundle/selected-lib") + ":"
                                    + sandboxRuntime.resolve("output/bmf/lib"),
                            "BMF_MODULE_PATH", sandboxRuntime.resolve("output/bmf").toString(),
                            "PYTHONDONTWRITEBYTECODE", "1",
                            "BMF_PICTURE_SAMPLER", bundle.hasNativeSampler() ? sandboxOperators + "/picture-sampling.so" : "")),
                    SecretExposure.none(), PrivilegePolicy.unprivileged(),
                    ResourceEnforcementLimits.captureOnly(captureBytes), DeviceExposurePolicy.none());
            return SandboxExecutionResolver.resolve(requirement, capabilities);
        } catch (IOException | IllegalArgumentException failure) {
            return rejected("BMF sandbox input preparation failed: " + failure.getClass().getSimpleName()
                    + (failure.getMessage() != null && failure.getMessage().startsWith("BMF ") ? " " + failure.getMessage() : ""));
        }
    }

    private static Path exact(Path path, String label) {
        java.util.Objects.requireNonNull(path, label);
        if (!path.isAbsolute() || !path.equals(path.normalize())) {
            throw new IllegalArgumentException(label + " must be absolute and normalized");
        }
        return path;
    }

    private static boolean isKnownOperation(String operation) {
        try {
            BmfOperation.ofOperationKey(operation);
            return !operation.equals(BmfOperation.MULTITRACK_COMPOSITE.operationKey()) && !operation.equals(BmfOperation.SOURCE_REPRESENTATION.operationKey());
        } catch (IllegalArgumentException unsupported) {
            return false;
        }
    }

    private static boolean validConcatEnds(List<String> ends, String duration) {
        var previous = com.example.platform.shared.time.MediaTime.ZERO;
        try {
            for (String end : ends) {
                if (!end.matches("[1-9][0-9]{0,18}/[1-9][0-9]{0,18}")) return false;
                var time = com.example.platform.shared.time.MediaTime.parse(end);
                if (!time.isGreaterThan(previous)) return false;
                previous = time;
            }
            return BmfCpuRuntimeAdapter.seconds(previous).equals(duration);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    private static RenderRaster parseRaster(String value) {
        if (!value.matches("[1-9][0-9]{1,3}x[1-9][0-9]{1,3}")) return null;
        int separator = value.indexOf('x');
        try {
            return new RenderRaster(Integer.parseInt(value.substring(0, separator)),
                    Integer.parseInt(value.substring(separator + 1)));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean validPlacement(String placement, String duration, RenderRaster raster) {
        String[] parts = placement.split(",", -1);
        if ((parts.length < 17 || parts.length > 19) || !List.of("V", "A").contains(parts[0])
                || !isNonNegativeSeconds(parts[1]) || !isNonNegativeSeconds(parts[2])) {
            return false;
        }
        var start = new java.math.BigDecimal(parts[1]);
        var end = new java.math.BigDecimal(parts[2]);
        if (start.compareTo(end) >= 0 || end.compareTo(new java.math.BigDecimal(duration)) > 0) {
            return false;
        }
        try {
            var gain = new java.math.BigDecimal(parts[3]);
            var pan = new java.math.BigDecimal(parts[5]);
            if (gain.compareTo(java.math.BigDecimal.ZERO) < 0
                    || gain.compareTo(new java.math.BigDecimal("2")) > 0
                    || !(parts[4].equals("0") || parts[4].equals("1"))
                    || pan.compareTo(new java.math.BigDecimal("-1")) < 0
                    || pan.compareTo(java.math.BigDecimal.ONE) > 0) {
                return false;
            }
            var x = new BigDecimal(parts[6]);
            var y = new BigDecimal(parts[7]);
            var scaleX = new BigDecimal(parts[8]);
            var scaleY = new BigDecimal(parts[9]);
            var degrees = new BigDecimal(parts[10]);
            var opacity = new java.math.BigDecimal(parts[15]);
            var left = new java.math.BigDecimal(parts[11]);
            var right = new java.math.BigDecimal(parts[12]);
            var top = new java.math.BigDecimal(parts[13]);
            var bottom = new java.math.BigDecimal(parts[14]);
            String[] fx = parts[16].split(";", -1);
            if (fx[fx.length - 1].startsWith("layer=")) {
                if (!parts[0].equals("V") || fx.length < 11 || (long)raster.width() * raster.height() > 2_073_600L) return false;
                String[] fields = fx[fx.length - 1].substring(6).split("!", -1);
                if (fields.length != 7 || !matchesClock(fields[1], parts[1]) || !matchesClock(fields[2], parts[2])
                        || !matchesClock(fields[3], fx[7]) || !matchesClock(fields[4], fx[8])
                        || !fields[5].matches("0|[1-9][0-9]{0,6}") || !fields[6].matches("0|[1-9][0-9]{0,6}")
                        || Integer.parseInt(fields[5]) > 1_000_000 || Integer.parseInt(fields[6]) > 1_000_000) return false;
                var layer = PictureLayer.parseSamples(fields[0]);
                if (layer.equals(PictureLayer.NORMAL)) return false;
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            if (fx[fx.length - 1].startsWith("spatial=")) {
                for (var edge : java.util.List.of(left, right, top, bottom)) {
                    if (edge.stripTrailingZeros().scale() > 6) return false;
                }
                if (!parts[0].equals("V") || fx.length < 11) return false;
                String[] spatial = fx[fx.length - 1].substring(8).split("\\|", -1);
                if (spatial.length != 4 || !spatial[0].matches("[01]") || !spatial[1].matches("[01]")) return false;
                var limit = BigDecimal.valueOf(10L * (raster.width() + raster.height()));
                for (int i = 2; i < 4; i++) {
                    if (spatial[i].length() > 32 || new BigDecimal(spatial[i]).abs().compareTo(limit) > 0) return false;
                }
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            boolean motion = fx[fx.length - 1].startsWith("motion=");
            if (motion) {
                if (!parts[0].equals("V") || parts.length != 17 || fx.length < 11
                        || !validMotion(fx[fx.length - 1].substring(7), parts, fx, scaleX, scaleY, raster)) return false;
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            if (fx[fx.length - 1].startsWith("blur=")) {
                String radius = fx[fx.length - 1].substring(5);
                if (!parts[0].equals("V") || fx.length < 11 || !radius.matches("[1-9][0-9]?")
                        || Integer.parseInt(radius) > com.example.platform.timeline.semantics.effect.BasicVideoEffect.MAX_BLUR_RADIUS) {
                    return false;
                }
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            if (fx[fx.length - 1].startsWith("mask=")) {
                if (!parts[0].equals("V") || fx.length < 11) return false;
                String[] mask = fx[fx.length - 1].substring(5).split("\\|", -1);
                if (mask.length != 4 || !matchesClock(mask[1], parts[1]) || !matchesClock(mask[2], parts[2])
                        || !matchesClock(mask[3], fx[7])) return false;
                SourceEdgeMask.parseSamples(mask[0]);
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            if (fx[fx.length - 1].startsWith("wipe=")) {
                if (fx.length != 11 && fx.length != 12 && fx.length != 15) return false;
                if (!parts[0].equals("V") || !validWipeTiming(fx[fx.length - 1], parts[1], parts[2], fx)) return false;
                fx = java.util.Arrays.copyOf(fx, fx.length - 1);
            }
            if ((fx.length != 10 && fx.length != 11 && fx.length != 14) || !isNonNegativeSeconds(fx[7])
                    || !isNonNegativeSeconds(fx[8]) || !isNonNegativeSeconds(fx[9])
                    || new java.math.BigDecimal(fx[8]).signum() <= 0) return false;
            if (motion && fx.length != 10) return false;
            if (fx.length == 11 && (!parts[0].equals("V") || !validOpacityCurve(fx))) return false;
            if (fx.length == 14 && (!parts[0].equals("V") || !validOpacityRamp(fx))) return false;
            if (parts[0].equals("A") && parts.length > 17
                    && !(parts.length == 18 && validAudioEnvelope(parts[17], start))) return false;
            if (parts[0].equals("V") && parts.length > 17 && (
                    !(parts.length == 19 && parts[17].isEmpty()) && !validPositionRamp(parts[17], fx[8]))) return false;
            if (parts.length == 19 && !validScaleRamp(parts[18], scaleX, scaleY, degrees, raster)) return false;
            var brightness = new java.math.BigDecimal(fx[0]);
            var contrast = new java.math.BigDecimal(fx[1]);
            var saturation = new java.math.BigDecimal(fx[2]);
            var fadeIn = new java.math.BigDecimal(fx[4]);
            var fadeOut = new java.math.BigDecimal(fx[5]);
            if (brightness.compareTo(java.math.BigDecimal.ONE.negate()) < 0
                    || brightness.compareTo(java.math.BigDecimal.ONE) > 0
                    || contrast.compareTo(java.math.BigDecimal.ZERO) < 0
                    || contrast.compareTo(new java.math.BigDecimal("2")) > 0
                    || saturation.compareTo(java.math.BigDecimal.ZERO) < 0
                    || saturation.compareTo(new java.math.BigDecimal("2")) > 0
                    || fadeIn.compareTo(java.math.BigDecimal.ZERO) < 0
                    || fadeOut.compareTo(java.math.BigDecimal.ZERO) < 0
                    || !(fx[3].equals("0") || fx[3].equals("1"))
                    || !(fx[6].equals("0") || fx[6].equals("1"))) return false;
            return x.abs().compareTo(BigDecimal.valueOf(16)) <= 0
                    && y.abs().compareTo(BigDecimal.valueOf(16)) <= 0
                    && degrees.compareTo(BigDecimal.valueOf(-180)) >= 0
                    && degrees.compareTo(BigDecimal.valueOf(180)) < 0
                    && scaleX.compareTo(java.math.BigDecimal.ZERO) > 0
                    && scaleX.compareTo(java.math.BigDecimal.TEN) <= 0
                    && scaleY.compareTo(java.math.BigDecimal.ZERO) > 0
                    && scaleY.compareTo(java.math.BigDecimal.TEN) <= 0
                    && opacity.compareTo(java.math.BigDecimal.ZERO) >= 0
                    && opacity.compareTo(java.math.BigDecimal.ONE) <= 0
                    && left.compareTo(java.math.BigDecimal.ZERO) >= 0
                    && right.compareTo(java.math.BigDecimal.ONE) <= 0
                    && top.compareTo(java.math.BigDecimal.ZERO) >= 0
                    && bottom.compareTo(java.math.BigDecimal.ONE) <= 0
                    && left.compareTo(right) < 0 && top.compareTo(bottom) < 0
                    && (parts[0].equals("A") || BmfCpuTranscodePlan.VideoPlacement.fitsIntermediateRaster(
                            raster, scaleX.doubleValue(), scaleY.doubleValue(), degrees.doubleValue()));
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    private static boolean validMotion(String token, String[] placement, String[] effect, BigDecimal sx,
            BigDecimal sy, RenderRaster raster) {
        if (token.length() > 25_000 || (long)raster.width() * raster.height() > 2_073_600L) return false;
        var parts = token.split("!", -1);
        if (parts.length != 7 || !matchesClock(parts[1], placement[1]) || !matchesClock(parts[2], placement[2])
                || !matchesClock(parts[3], effect[7]) || !matchesClock(parts[4], effect[8])) return false;
        for (int i = 5; i <= 6; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,6}") || Integer.parseInt(parts[i]) > 1_000_000) return false;
        }
        var duration = MediaTime.parse(parts[4]);
        if (MediaTime.parse(parts[3]).compareTo(duration) >= 0) return false;
        var animation = com.example.platform.timeline.semantics.effect.PictureAnimation.parseSamples(parts[0]);
        var base = new com.example.platform.timeline.semantics.effect.VideoTransform(0, 0, sx.movePointRight(6).intValueExact(),
                sy.movePointRight(6).intValueExact(), 0, 0, 1_000_000, 0, 1_000_000, 1_000_000);
        animation.requireFits(duration, base);
        return true;
    }

    private static boolean matchesClock(String exact, String decimal) {
        var time = MediaTime.parse(exact);
        return time.toString().equals(exact) && BmfCpuRuntimeAdapter.seconds(time).equals(decimal);
    }

    private static boolean validWipeTiming(String token, String placedStart, String placedEnd, String[] fx) {
        String time = "(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})";
        if (token.length() > 250 || !token.matches("wipe=" + time + "(?:\\|" + time + "){5}(?:\\|[LRTBADUV]\\|[LRTBADUV](?:\\|[LS]\\|[LS])?)?")) return false;
        try {
            var fields = token.substring(5).split("\\|");
            var start = com.example.platform.shared.time.MediaTime.parse(fields[0]);
            var end = com.example.platform.shared.time.MediaTime.parse(fields[1]);
            var elapsed = com.example.platform.shared.time.MediaTime.parse(fields[2]);
            var authored = com.example.platform.shared.time.MediaTime.parse(fields[3]);
            var incoming = com.example.platform.shared.time.MediaTime.parse(fields[4]);
            var outgoing = com.example.platform.shared.time.MediaTime.parse(fields[5]);
            boolean validDirections = fields.length == 6 || ((fields[6].equals("L") || incoming.ticks() > 0)
                    && (fields[7].equals("L") || outgoing.ticks() > 0));
            boolean validCurves = fields.length < 10 || ((fields[8].equals("L") || incoming.ticks() > 0)
                    && (fields[9].equals("L") || outgoing.ticks() > 0));
            return validDirections && validCurves && start.isLessThan(end) && (incoming.ticks() > 0 || outgoing.ticks() > 0)
                    && BmfCpuRuntimeAdapter.seconds(start).equals(placedStart)
                    && BmfCpuRuntimeAdapter.seconds(end).equals(placedEnd)
                    && BmfCpuRuntimeAdapter.seconds(elapsed).equals(fx[7])
                    && BmfCpuRuntimeAdapter.seconds(authored).equals(fx[8])
                    && (incoming.ticks() == 0 || BmfCpuRuntimeAdapter.seconds(incoming).equals(fx[9]))
                    && outgoing.isLessThan(authored) && incoming.add(outgoing).isLessThanOrEqualTo(authored)
                    && (incoming.ticks() > 0 || new BigDecimal(fx[9]).compareTo(
                            new BigDecimal(BmfCpuRuntimeAdapter.seconds(authored.subtract(outgoing)))) <= 0)
                    && elapsed.add(end.subtract(start)).isLessThanOrEqualTo(authored);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    private record SubtitleInput(String timing, BlockRasterRecipe recipe, FadeRaster fade,
                                 DecorationRaster decoration, AnimationRaster animation) {}

    private static SubtitleInput parseSubtitle(String block) {
        if (block.length() > 3_600 + 3_201 + 90 + 80 + 200) return null;
        String[] values = block.split(",", -1);
        String timeShape = "(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})";
        if ((values.length < 8 || values.length > 13) || !values[0].matches("[0-9]{1,10}") || !values[1].matches("[0-9]{1,10}")
                || Long.parseLong(values[0]) >= Long.parseLong(values[1])
                || !values[2].matches(timeShape) || !values[3].matches(timeShape)
                || !values[5].matches("[1-9][0-9]{1,2}") || !values[6].matches("[1-9][0-9]")
                || values[7].length() > 1_536 || (values.length >= 9 && !values[8].matches("[a-z0-9-]{1,40}"))) return null;
        String sample = timeShape + ";-?[0-9]{1,8};-?[0-9]{1,8};[0-9]{1,7}";
        if (!values[4].matches(sample + "(?:\\|" + sample + "){0,15}")) return null;
        try {
            com.example.platform.shared.time.MediaTime.parse(values[2]);
            com.example.platform.shared.time.MediaTime.parse(values[3]);
            com.example.platform.shared.time.MediaTime previous = null;
            for (String entry : values[4].split("\\|")) {
                var fields = entry.split(";");
                var time = com.example.platform.shared.time.MediaTime.parse(fields[0]);
                if (previous != null && !previous.isLessThan(time)) return null;
                if (Math.abs(Integer.parseInt(fields[1])) > 16_000_000 || Math.abs(Integer.parseInt(fields[2])) > 16_000_000
                        || Integer.parseInt(fields[3]) > 1_000_000) return null;
                previous = time;
            }
            byte[] decoded = Base64.getUrlDecoder().decode(values[7]);
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded)).toString();
            int width = Integer.parseInt(values[5]);
            int size = Integer.parseInt(values[6]);
            var decoration = DecorationRaster.parse(values.length >= 12 && !values[11].isEmpty() ? values[11] : null);
            var animation = AnimationRaster.parse(values.length == 13 ? values[12] : null);
            if (decoration != null && (decoration.firstFrame() < Long.parseLong(values[0])
                    || decoration.endFrame() > Long.parseLong(values[1]))) return null;
            return new SubtitleInput(String.join(",", java.util.Arrays.copyOf(values, 5)),
                    BlockRasterRecipe.fromEncodedRuns(text, width, size, values.length >= 9 ? values[8] : null,
                            values.length >= 10 && !values[9].isEmpty() ? values[9] : null),
                    FadeRaster.parse(values.length >= 11 && !values[10].isEmpty() ? values[10] : null), decoration, animation);
        } catch (ArithmeticException | IllegalArgumentException | java.nio.charset.CharacterCodingException malformed) {
            return null;
        }
    }

    /** One private input set per launch. Names are generated here, never supplied by a cue. */
    private static final class PreparedInputs implements Closeable {
        private record RasterKey(BlockRasterRecipe recipe, int width, RasterRange selection, boolean selected) {}
        private final Map<RasterKey, Path> files = new LinkedHashMap<>();
        private record DecorationKey(String id, int width) {}
        private final Map<DecorationKey, Path> decorations = new LinkedHashMap<>();
        private final List<Path> allocated = new ArrayList<>();
        private Path directory;

        Path operators(BmfOperatorBundle bundle) throws IOException {
            if (directory == null) directory = Files.createTempDirectory("bmf-graph-inputs-");
            Path root = Files.createDirectory(directory.resolve("operators"));
            allocated.add(root);
            bundle.materialize(root, allocated);
            return root;
        }

        Path raster(BlockRasterRecipe recipe, int destinationWidth, RasterRange selection, boolean selected) throws IOException {
            var key = new RasterKey(recipe, destinationWidth, selection, selected);
            Path existing = files.get(key);
            if (existing != null) return existing;
            byte[] png = recipe.png(destinationWidth, selection, selected);
            if (directory == null) directory = Files.createTempDirectory("bmf-subtitle-inputs-");
            Path target = directory.resolve("block-" + files.size() + ".png");
            allocated.add(target);
            Files.write(target, png, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            files.put(key, target);
            return target;
        }

        Path decoration(DecorationRaster recipe, int destinationWidth) throws IOException {
            var key = new DecorationKey(recipe.assetId(), destinationWidth);
            Path existing = decorations.get(key);
            if (existing != null) return existing;
            byte[] png = recipe.png(destinationWidth);
            if (directory == null) directory = Files.createTempDirectory("bmf-subtitle-inputs-");
            Path target = directory.resolve("decoration-" + decorations.size() + ".png");
            allocated.add(target);
            Files.write(target, png, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            decorations.put(key, target);
            return target;
        }

        @Override public void close() throws IOException {
            IOException failure = null;
            for (Path file : allocated.reversed()) {
                try { Files.deleteIfExists(file); }
                catch (IOException cleanup) {
                    if (failure == null) failure = cleanup;
                    else failure.addSuppressed(cleanup);
                }
            }
            if (directory != null) {
                try { Files.deleteIfExists(directory); }
                catch (IOException cleanup) {
                    if (failure == null) failure = cleanup;
                    else failure.addSuppressed(cleanup);
                }
            }
            if (failure != null) throw failure;
        }
    }

    private static boolean validAudioEnvelope(String token, BigDecimal placementStart) {
        String time = RenderDependency.AudioFades.TIME_PATTERN;
        String pair = time + ";[0-9]{1,7}";
        if (token.length() > 1200) return false;
        try {
            var fields = token.split("~", -1);
            if (fields.length != 4 && fields.length != 6 && fields.length != 8) return false;
            for (int index = 0; index < 3; index++) {
                if (!fields[index].matches(time)) return false;
            }
            var exactStart = com.example.platform.shared.time.MediaTime.parse(fields[0]);
            var startSeconds = BigDecimal.valueOf(exactStart.ticks()).divide(BigDecimal.valueOf(exactStart.timeScale()),
                    9, java.math.RoundingMode.HALF_UP);
            if (startSeconds.compareTo(placementStart) != 0) return false;
            var elapsed = com.example.platform.shared.time.MediaTime.parse(fields[1]);
            var duration = com.example.platform.shared.time.MediaTime.parse(fields[2]);
            if (elapsed.compareTo(duration) >= 0) return false;
            var fades = RenderDependency.AudioFades.NONE;
            if (fields.length >= 6) {
                fades = fields.length == 8
                        ? RenderDependency.AudioFades.parse(fields[4], fields[5], fields[6], fields[7])
                        : RenderDependency.AudioFades.parse(fields[4], fields[5]);
                if (!fades.active() || (fields.length == 8) != fades.hasCrossfade()) return false;
                fades.requireFits(duration);
            }
            if (!fields[3].isEmpty()) {
                if (!fields[3].matches(pair + "(?:\\|" + pair + "){1,15}")) return false;
                RenderDependency.GainRamp.parseSamples(fields[3]).validateRelative(duration.subtract(fades.crossfadeOut()));
            } else if (fields.length == 4) return false;
            return true;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    private static boolean validScaleRamp(String token, BigDecimal sx, BigDecimal sy, BigDecimal degrees, RenderRaster raster) {
        String time = "(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})";
        String pair = time + ";[1-9][0-9]{0,13}(?:;S)?";
        if (token.length() > 1240 || !token.matches(time + "~" + time + "~" + time + "~" + time + "~"
                + pair + "(?:\\|" + pair + "){1,15}")) return false;
        try {
            var fields = token.split("~");
            var start = com.example.platform.shared.time.MediaTime.parse(fields[0]);
            var end = com.example.platform.shared.time.MediaTime.parse(fields[1]);
            var elapsed = com.example.platform.shared.time.MediaTime.parse(fields[2]);
            var duration = com.example.platform.shared.time.MediaTime.parse(fields[3]);
            if (elapsed.compareTo(duration) >= 0 || start.compareTo(end) >= 0) return false;
            var ramp = RenderDependency.ScaleRamp.parseSamples(fields[4]);
            ramp.validateRelative(duration, sx.movePointRight(6).intValueExact(), sy.movePointRight(6).intValueExact());
            return !ramp.changesScale()
                    || com.example.platform.execution.compatibility.MediaLoweringEnvelope.fitsAnimatedScaleRaster(
                            raster, sx.doubleValue(), sy.doubleValue(), degrees.doubleValue());
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return false;
        }
    }

    private static boolean validPositionRamp(String token, String authoredDuration) {
        // Only exact nonnegative times and signed fixed-point integers may enter the graph compiler.
        String time = "(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})";
        String pair = time + ";-?[0-9]{1,8};-?[0-9]{1,8}(?:;S)?";
        if (token.length() > 1024 || !token.matches(pair + "(?:\\|" + pair + "){1,15}")) return false;
        try {
            var ramp = RenderDependency.PositionRamp.parseSamples(token);
            return ramp.endsWithin(new BigDecimal(authoredDuration));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean validOpacityCurve(String[] fx) {
        if (!fx[10].startsWith("opacity=")) return false;
        try {
            var keys = com.example.platform.timeline.semantics.effect.OpacityKeys.parseSamples(fx[10].substring(8));
            var end = keys.lastTime();
            return keys.keys().size() > 2 && BigDecimal.valueOf(end.ticks()).divide(BigDecimal.valueOf(end.timeScale()),
                    9, java.math.RoundingMode.HALF_UP).compareTo(new BigDecimal(fx[8])) <= 0;
        } catch (ArithmeticException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean validOpacityRamp(String[] fx) {
        String exactTime = "(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})";
        if (!fx[10].matches(exactTime) || !fx[12].matches(exactTime)) return false;
        try {
            var start = com.example.platform.shared.time.MediaTime.parse(fx[10]);
            var span = com.example.platform.shared.time.MediaTime.parse(fx[12]);
            var end = start.add(span);
            var endSeconds = BigDecimal.valueOf(end.ticks()).divide(BigDecimal.valueOf(end.timeScale()),
                    9, java.math.RoundingMode.HALF_UP);
            return span.ticks() > 0 && endSeconds.compareTo(new BigDecimal(fx[8])) <= 0
                    && validOpacityValue(fx[11]) && validOpacityValue(fx[13]);
        } catch (ArithmeticException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean validOpacityValue(String token) {
        if (token.length() > 24 || !token.matches("[0-9]+(?:\\.[0-9]+)?(?:E-?[0-9]{1,3})?")) return false;
        BigDecimal value = new BigDecimal(token);
        return value.signum() >= 0 && value.compareTo(BigDecimal.ONE) <= 0;
    }

    private static boolean validMappedTiming(String operation, List<String> timing) {
        boolean picture = operation.equals("decode");
        boolean audio = operation.equals("audio-decode");
        boolean hold = timing.getFirst().equals("hold");
        if ((!picture && !audio) || (audio && hold)
                || timing.size() != (picture ? hold ? 4 : 9 : 6)) return false;
        int exactFields = picture && !hold ? 5 : timing.size();
        if ((exactFields != timing.size() && !BmfReversePictureWorkspace.validTokens(timing.subList(exactFields, timing.size())))
                || timing.subList(1, exactFields).stream().anyMatch(token -> !token.matches("0|[0-9]{1,19}/[1-9][0-9]{0,18}"))) {
            return false;
        }
        try {
            if (picture) {
                var fps = MediaTime.parse(timing.get(1));
                if (fps.ticks() <= 0 || fps.isGreaterThan(MediaTime.parse("120/1"))) return false;
                if (hold) {
                    var duration = MediaTime.parse(timing.get(3));
                    return duration.ticks() > 0 && !duration.isGreaterThan(MediaTime.parse("60/1"));
                }
            }
            var hi = MediaTime.parse(timing.get(picture ? 2 : 1));
            var speed = MediaTime.parse(timing.get(picture ? 3 : 2));
            var duration = MediaTime.parse(timing.get(picture ? 4 : 3));
            if (speed.isLessThan(MediaTime.parse("1/4")) || speed.isGreaterThan(MediaTime.parse("4/1"))
                    || duration.ticks() <= 0 || duration.isGreaterThan(MediaTime.parse("30/1"))) return false;
            var lo = hi.subtract(duration.multiplyRational(speed.ticks(), speed.timeScale()));
            if (lo.isLessThan(MediaTime.ZERO)) return false;
            if (picture) return true;
            var trimLo = MediaTime.parse(timing.get(4));
            var trimHi = MediaTime.parse(timing.get(5));
            return !lo.isLessThan(trimLo) && !hi.isGreaterThan(trimHi);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            return false;
        }
    }

    private static boolean validRetimedTiming(String operation, String duration, List<String> timing) {
        boolean picture = operation.equals("decode");
        boolean audio = operation.equals("audio-decode");
        String positiveRatio = "[1-9][0-9]{0,18}/[1-9][0-9]{0,18}";
        if ((!picture && !audio) || timing.size() != (picture ? 3 : 5)
                || new BigDecimal(duration).signum() <= 0
                || !timing.get(0).matches(positiveRatio)
                || !timing.get(1).matches("0|[0-9]{1,19}/[1-9][0-9]{0,18}")
                || !timing.get(2).matches(positiveRatio)
                || (audio && (!timing.get(3).matches("[0-9]{1,19}/[1-9][0-9]{0,18}")
                        || !timing.get(4).matches(positiveRatio)))) return false;
        try {
            var first = MediaTime.parse(timing.get(0));
            var phase = MediaTime.parse(timing.get(1));
            var third = MediaTime.parse(timing.get(2));
            var speed = picture ? third : first;
            if (speed.isLessThan(MediaTime.ofRational(1, 4)) || speed.isGreaterThan(MediaTime.ofRational(4, 1))) {
                return false;
            }
            if (picture) return true;
            var sourceEnd = phase.add(third.multiplyRational(speed.ticks(), speed.timeScale()));
            return !phase.isLessThan(MediaTime.parse(timing.get(3)))
                    && !MediaTime.parse(timing.get(4)).isLessThan(sourceEnd);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            return false;
        }
    }

    private static boolean isNonNegativeSeconds(String value) {
        return value.matches("[0-9]+(\\.[0-9]{1,9})?");
    }

    private static SandboxResolution rejected(String reason) {
        return new SandboxResolution.Rejected(SandboxFailure.of(
                SandboxFailureCode.SANDBOX_POLICY_UNSATISFIABLE, reason, Set.of()));
    }
}
