package com.example.platform.runtime;

import com.example.platform.sandbox.BubblewrapSandboxCapabilityDetector;
import com.example.platform.sandbox.BubblewrapSandboxDetection;
import com.example.platform.sandbox.DeviceExposurePolicy;
import com.example.platform.sandbox.EnvironmentPolicy;
import com.example.platform.sandbox.FilesystemPolicy;
import com.example.platform.sandbox.NetworkPolicy;
import com.example.platform.sandbox.PrivilegePolicy;
import com.example.platform.sandbox.ProcessRequirement;
import com.example.platform.sandbox.ResourceEnforcementLimits;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.sandbox.SandboxExecutionRequirement;
import com.example.platform.sandbox.SandboxExecutionResolver;
import com.example.platform.sandbox.SandboxExecutionResult;
import com.example.platform.sandbox.SandboxResolution;
import com.example.platform.sandbox.SecretExposure;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * P1-1A.7: the production bounded start probe.
 *
 * <p>It composes the exact sandbox boundary the real execution uses — the same launcher resolution
 * ({@link BubblewrapSandboxCapabilityDetector#detect()}), the same root-only filesystem policy, the
 * same environment clearing and the same no-network/unprivileged/device-none policies — and runs the
 * caller-supplied executable with a bounded argv. It adds no package manager, no dynamic-linker
 * emulation and no library enumeration: it observes whether the process starts.
 */
public final class BubblewrapSandboxedExecutableStartProbe
        implements SandboxedExecutableStartProbe {

    private static final String TEMPORARY_DIRECTORY = ".sandbox-tmp";
    private static final String OUTPUT_DIRECTORY = ".sandbox-output";

    private final Path workspaceRoot;
    private final Duration timeout;
    private final long captureBytes;

    public BubblewrapSandboxedExecutableStartProbe(
            Path workspaceRoot, Duration timeout, long captureBytes) {
        this.workspaceRoot = Objects.requireNonNull(workspaceRoot, "workspaceRoot")
                .toAbsolutePath()
                .normalize();
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.captureBytes = captureBytes;
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("probe timeout must be positive");
        }
        if (captureBytes <= 0) {
            throw new IllegalArgumentException("probe capture budget must be positive");
        }
    }

    @Override
    public Result probe(Path executable, List<String> arguments) {
        Objects.requireNonNull(executable, "executable");
        Objects.requireNonNull(arguments, "arguments");
        Path normalized = executable.toAbsolutePath().normalize();
        return launch(normalized, arguments, normalized);
    }

    /** Only the installed FFmpeg contribution may attest the launcher, loader,
     * payload, libraries and font. Never infer a distribution from a filename. */
    public Result probeDistribution(Path executable,
            com.example.platform.providerplugin.ProviderPluginContribution plugin,
            ProviderExecutableDependencyProbe classifier) {
        Path normalized = executable.toAbsolutePath().normalize();
        Path root = normalized.getParent();
        try {
            if (!"media.transcode.ffmpeg".equals(plugin.pluginId()) || !"1.4.0".equals(plugin.pluginVersion())
                    || !"ffmpeg.cpu.native-pull.v1".equals(plugin.providerBindingPin().providerImplementationId().value())
                    || root == null || !root.toRealPath().equals(root)
                    || !readOnlyTree(root)) {
                return new Result(Status.UNKNOWN, "", "unsupported or writable distribution");
            }
            var context = new com.example.platform.providerplugin.ProviderPluginRuntimeContext(
                    normalized, workspaceRoot, timeout, captureBytes, SandboxCancellation.never(), root.resolve("font.otf"));
            // Reuse the contribution's full, digest-pinned verification rather than
            // introducing a second manifest or inspecting shell script contents.
            Objects.requireNonNull(plugin.createRuntimeBinding(context));
            for (String file : List.of("lib/ld-linux-x86-64.so.2", "lib/ffmpeg.bin")) {
                if (classifier.probe(root.resolve(file)).status() == ProviderExecutableDependencyProbe.Status.UNKNOWN) {
                    return new Result(Status.UNKNOWN, "", "unclassified runtime component");
                }
            }
            var observed = launch(normalized, List.of("-version"), root);
            if (observed.status() != Status.STARTED) return observed;
            Objects.requireNonNull(plugin.createRuntimeBinding(context));
            if (!readOnlyTree(root)) {
                return new Result(Status.UNKNOWN, "", "runtime mount changed");
            }
            return observed;
        } catch (IOException | RuntimeException unavailable) {
            return new Result(Status.UNKNOWN, "", unavailable.getClass().getSimpleName());
        }
    }

    private static boolean readOnlyTree(Path root) throws IOException {
        try (var lines = java.nio.file.Files.lines(Path.of("/proc/self/mountinfo"))) {
            return readOnlyTree(root, lines.iterator());
        }
    }

    // Files on a bind mount can have the same device number as a writable
    // parent. Check the actual namespace and reject overlays inside the tree.
    static boolean readOnlyTree(Path root, java.util.Iterator<String> mounts) {
        String path = root.toString();
        if (!path.matches("/[a-zA-Z0-9_./-]+")) return false;
        int depth = 0;
        boolean readOnly = false;
        while (mounts.hasNext()) {
            var fields = mounts.next().split(" ", 7);
            if (fields.length < 7 || !fields[4].startsWith("/")) return false;
            String mount = fields[4];
            if (mount.startsWith(path + "/")) return false;
            if (!(mount.equals("/") || mount.equals(path) || path.startsWith(mount + "/"))) continue;
            if (mount.length() == depth) return false;
            if (mount.length() > depth) {
                depth = mount.length();
                var options = List.of(fields[5].split(","));
                readOnly = options.contains("ro") && !options.contains("rw");
            }
        }
        return readOnly;
    }

    private Result launch(Path normalized, List<String> arguments, Path input) {
        BubblewrapSandboxDetection detection = BubblewrapSandboxCapabilityDetector.detect();
        if (detection.launcher().isEmpty()) {
            return new Result(Status.UNKNOWN, "", detection.diagnostic());
        }
        try {
            SandboxExecutionRequirement requirement = new SandboxExecutionRequirement(
                    ProcessRequirement.of(
                            Set.of(normalized.toString()),
                            normalized.toString(),
                            List.copyOf(arguments),
                            timeout),
                    FilesystemPolicy.exact(
                            Set.of(input),
                            workspaceRoot,
                            workspaceRoot.resolve(TEMPORARY_DIRECTORY),
                            workspaceRoot.resolve(OUTPUT_DIRECTORY),
                            workspaceRoot),
                    NetworkPolicy.none(),
                    // Exactly the environment map the production execution policy sets.
                    EnvironmentPolicy.exact(Map.of(
                            "PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C")),
                    SecretExposure.none(),
                    PrivilegePolicy.unprivileged(),
                    ResourceEnforcementLimits.captureOnly(captureBytes),
                    DeviceExposurePolicy.none());
            var launcher = detection.launcher().orElseThrow();
            SandboxResolution resolution =
                    SandboxExecutionResolver.resolve(requirement, launcher.capabilities());
            if (resolution instanceof SandboxResolution.Rejected rejected) {
                return new Result(Status.FAILED, "", rejected.failure().code().name());
            }
            SandboxExecutionResult result = launcher.launch(
                    ((SandboxResolution.Resolved) resolution).specification(),
                    SandboxCancellation.never());
            if (result.failure().isPresent()) {
                return new Result(Status.FAILED, "", result.failure().orElseThrow().code().name());
            }
            if (result.observation() == null || result.observation().cleanup() == null
                    || !result.observation().cleanup().completed() || result.stdout().truncated()
                    || result.stderr().truncated()) {
                return new Result(Status.UNKNOWN, "", "incomplete sandbox observation");
            }
            if (result.exitCode().orElse(-1) != 0) {
                return new Result(Status.FAILED, "", "exit code " + result.exitCode().orElse(-1));
            }
            return new Result(Status.STARTED, result.stdout().utf8(), "exit 0");
        } catch (IOException | RuntimeException failure) {
            return new Result(Status.UNKNOWN, "", failure.getClass().getSimpleName());
        }
    }
}
