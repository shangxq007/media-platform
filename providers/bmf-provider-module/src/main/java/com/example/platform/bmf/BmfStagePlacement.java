package com.example.platform.bmf;

import com.example.platform.workerfabric.domain.CpuArchitecture;
import com.example.platform.workerfabric.domain.ProviderHardwareAvailableEvidence;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Provider-private placement for the stages in one physical command. Device detection alone is insufficient. */
public final class BmfStagePlacement {
    enum Stage {
        DECODE("software-decode", "nvdec"), PICTURE("picture-reference", "cuda-picture"),
        AUDIO("stereo-pcm", null), ENCODE("software-encode", "nvenc");

        final String cpu;
        final String accelerator;
        Stage(String cpu, String accelerator) {
            this.cpu = cpu;
            this.accelerator = accelerator;
        }
    }

    enum Preference { CPU, PREFER, REQUIRE }
    record Selection(Stage stage, String implementation, String memory, String reason) {}
    record Plan(List<Selection> selections, List<String> transfers) {}

    private final Map<Stage, Preference> requests;
    public static final BmfStagePlacement CPU = new BmfStagePlacement(Map.of());

    private final java.util.function.BooleanSupplier allowLocalFallback;

    private BmfStagePlacement(Map<Stage, Preference> requests) {
        this(requests, () -> true);
    }

    private BmfStagePlacement(Map<Stage, Preference> requests, java.util.function.BooleanSupplier allowLocalFallback) {
        this.allowLocalFallback = java.util.Objects.requireNonNull(allowLocalFallback);
        this.requests = Map.copyOf(requests);
    }

    public BmfStagePlacement withLocalFallback(java.util.function.BooleanSupplier permitted) {
        return new BmfStagePlacement(requests, permitted);
    }

    public static BmfStagePlacement parse(String setting) {
        var requests = new EnumMap<Stage, Preference>(Stage.class);
        if (!setting.isBlank()) {
            for (String field : setting.split(",", -1)) {
                var parts = field.trim().toUpperCase(Locale.ROOT).split("=", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Expected BMF stage=CPU|PREFER|REQUIRE");
                var stage = Stage.valueOf(parts[0]);
                var preference = Preference.valueOf(parts[1]);
                if (requests.put(stage, preference) != null) throw new IllegalArgumentException("Duplicate BMF stage");
            }
        }
        return new BmfStagePlacement(requests);
    }

    public com.example.platform.workerfabric.domain.ProviderHardwareRequirement requirement(
            com.example.platform.workerfabric.domain.ProviderHardwareRequirement base) {
        var features = new ArrayList<>(base.requiredCodecOrFilterFeatures());
        for (Stage stage : Stage.values()) {
            if (requests.get(stage) != Preference.REQUIRE) continue;
            if (stage.accelerator == null) throw new IllegalArgumentException("No accelerated implementation for BMF " + stage);
            features.add(stage.accelerator);
        }
        return new com.example.platform.workerfabric.domain.ProviderHardwareRequirement(
                base.providerImplementationId(), base.cpuArchitecture(), base.deviceRequirement(),
                base.requiredProviderBuildFeatures(), features, base.requiredSandboxPermissions());
    }

    /** Stage restrictions for this CPU implementation and the current machine policy. */
    public Map<String,String> cpuRestrictions(boolean allowFallback) {
        var reasons = new java.util.TreeMap<String,String>();
        requests.forEach((stage, preference) -> {
            if (preference == Preference.REQUIRE) reasons.put(stage.name(), "ACCELERATOR_REQUIRED");
            if (preference == Preference.PREFER && !allowFallback) reasons.put(stage.name(), "CPU_FALLBACK_PROHIBITED");
        });
        return Map.copyOf(reasons);
    }

    public String mandatoryRestriction(String capability, Map<String,String> restrictions) {
        var operations = java.util.Arrays.stream(BmfOperation.values())
                .filter(op -> op.capabilityId().equals(capability)).toList();
        if (operations.isEmpty()) return null;
        for (Stage stage : Stage.values()) {
            if (restrictions.containsKey(stage.name()) && operations.stream().allMatch(op ->
                    stages(op, false, op == BmfOperation.MULTITRACK_ENCODE).contains(stage))) {
                return restrictions.get(stage.name());
            }
        }
        return null;
    }

    public static java.util.Set<String> usedStages(com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit unit) {
        BmfOperation operation = BmfOperation.ofOperationKey(unit.operationKey());
        boolean picture = false;
        boolean audio = operation == BmfOperation.MULTITRACK_ENCODE;
        if (operation == BmfOperation.MULTITRACK_COMPOSITE) {
            for (var input : unit.typedInputs()) {
                if (input.dependencyVariant() instanceof com.example.platform.render.domain.renderplan.RenderDependency.TimedTrackInput track) {
                    audio |= track.audio();
                    picture |= track.effect().animation().isPresent()
                            || !track.effect().layer().equals(com.example.platform.timeline.semantics.effect.PictureLayer.NORMAL);
                }
            }
        }
        return stages(operation,picture,audio).stream().map(Stage::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    String distributionIdentity(String runtime) {
        var identity = new StringBuilder(runtime);
        for (Stage stage : Stage.values()) {
            var preference = requests.getOrDefault(stage, Preference.CPU);
            if (preference != Preference.CPU) identity.append('/').append(stage).append('=').append(preference);
        }
        return identity.toString();
    }

    public static ProviderHardwareAvailableEvidence cpuEvidence(CpuArchitecture architecture) {
        return new ProviderHardwareAvailableEvidence(architecture,
                List.of("bmf.cpu.enabled", "bmf.ffmpeg.enabled", "bmf.python.enabled"),
                List.of(), List.of("ambient-module-authority.disabled"), Optional.empty());
    }

    Plan select(List<Stage> stages, ProviderHardwareAvailableEvidence available, boolean nativeSampler) {
        var selected = new ArrayList<Selection>();
        var transfers = new ArrayList<String>();
        boolean fallbackAllowed = allowLocalFallback.getAsBoolean();
        String memory = "host";
        for (Stage stage : stages) {
            var preference = requests.getOrDefault(stage, Preference.CPU);
            boolean accelerated = preference != Preference.CPU && stage.accelerator != null
                    && available.codecOrFilterFeatures().contains(stage.accelerator);
            if (preference == Preference.PREFER && !accelerated && !fallbackAllowed) {
                throw new IllegalArgumentException("BMF " + stage + " CPU fallback prohibited by local policy");
            }
            if (preference == Preference.REQUIRE && !accelerated) {
                throw new IllegalArgumentException("BMF " + stage + " requires a verified accelerated operator; "
                        + "choose CPU or permit fallback, or bind a Worker with that implementation");
            }
            String target = accelerated ? "device" : "host";
            if (!memory.equals(target)) transfers.add(memory + "->" + target + "@" + stage);
            memory = target;
            String cpu = stage == Stage.PICTURE && nativeSampler ? "picture-native" : stage.cpu;
            selected.add(new Selection(stage, (accelerated ? stage.accelerator : cpu) + "-v1", target,
                    !accelerated && preference == Preference.PREFER ? "accelerator-unavailable" : "selected"));
        }
        if (!memory.equals("host")) transfers.add("device->host@output");
        return new Plan(List.copyOf(selected), List.copyOf(transfers));
    }

    static List<Stage> stages(BmfOperation operation, boolean pictureSampler, boolean audio) {
        var stages = new ArrayList<Stage>();
        if (operation == BmfOperation.AUDIO_DECODE) return List.of(Stage.AUDIO);
        stages.add(Stage.DECODE);
        if (pictureSampler) stages.add(Stage.PICTURE);
        if (audio) stages.add(Stage.AUDIO);
        stages.add(Stage.ENCODE);
        return List.copyOf(stages);
    }
}
