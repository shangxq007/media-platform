package com.example.platform.execution.compatibility;

import com.example.platform.execution.compatibility.StaticCompatibilityConstraint.BoundaryContractId;
import com.example.platform.execution.compatibility.StaticCompatibilityConstraint.CodecId;
import com.example.platform.execution.compatibility.StaticCompatibilityConstraint.ProviderRuntimeClass;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.render.domain.renderplan.RenderNodeKind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Frozen non-capability support declaration used by Stage 1. Capability support remains solely in
 * {@code ProviderCapabilityProfile}; this type contains no capability identity.
 */
public record ProviderStaticCompatibility(
        Knowledge knowledge,
        List<ArtifactRequirementKind> supportedArtifactRequirements,
        List<CodecId> supportedCodecs,
        List<StaticCompatibilityConstraint.ProviderDeviceKind> supportedDeviceKinds,
        List<ProviderRuntimeClass> supportedRuntimeClasses,
        List<SandboxMode> supportedSandboxModes,
        List<DeterminismClass> supportedDeterminismClasses,
        List<BoundaryContractId> supportedBoundaryContracts,
        LoweringSupport loweringSupport,
        MediaLoweringEnvelope mediaLowering) {

    public ProviderStaticCompatibility(
        Knowledge knowledge,
        List<ArtifactRequirementKind> supportedArtifactRequirements,
        List<CodecId> supportedCodecs,
        List<StaticCompatibilityConstraint.ProviderDeviceKind> supportedDeviceKinds,
        List<ProviderRuntimeClass> supportedRuntimeClasses,
        List<SandboxMode> supportedSandboxModes,
        List<DeterminismClass> supportedDeterminismClasses,
        List<BoundaryContractId> supportedBoundaryContracts,
        LoweringSupport loweringSupport) {
        this(knowledge, supportedArtifactRequirements, supportedCodecs, supportedDeviceKinds,
                supportedRuntimeClasses, supportedSandboxModes, supportedDeterminismClasses,
                supportedBoundaryContracts, loweringSupport, MediaLoweringEnvelope.GENERIC);
    }

    public ProviderStaticCompatibility {
        Objects.requireNonNull(knowledge, "knowledge");
        supportedArtifactRequirements = canonical(
                supportedArtifactRequirements, Comparator.naturalOrder(), "supportedArtifactRequirements");
        supportedCodecs = canonical(
                supportedCodecs, Comparator.comparing(CodecId::value), "supportedCodecs");
        supportedDeviceKinds = canonical(
                supportedDeviceKinds, Comparator.naturalOrder(), "supportedDeviceKinds");
        supportedRuntimeClasses = canonical(
                supportedRuntimeClasses, Comparator.naturalOrder(), "supportedRuntimeClasses");
        supportedSandboxModes = canonical(
                supportedSandboxModes, Comparator.naturalOrder(), "supportedSandboxModes");
        supportedDeterminismClasses = canonical(
                supportedDeterminismClasses, Comparator.naturalOrder(), "supportedDeterminismClasses");
        supportedBoundaryContracts = canonical(
                supportedBoundaryContracts,
                Comparator.comparing(BoundaryContractId::value),
                "supportedBoundaryContracts");
        Objects.requireNonNull(loweringSupport, "loweringSupport");
        Objects.requireNonNull(mediaLowering, "mediaLowering");
        if (loweringSupport == LoweringSupport.VISUAL_H264_TEXT_V2
                && mediaLowering != MediaLoweringEnvelope.VISUAL_H264_V1) {
            throw new IllegalArgumentException("Timed text requires the visual H.264 base envelope");
        }
    }

    public static ProviderStaticCompatibility unknown() {
        return new ProviderStaticCompatibility(
                Knowledge.UNKNOWN,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                LoweringSupport.UNKNOWN);
    }

    private static <T> List<T> canonical(
            List<T> values, Comparator<? super T> comparator, String fieldName) {
        Objects.requireNonNull(values, fieldName);
        var copy = new ArrayList<T>(values.size());
        for (T value : values) {
            copy.add(Objects.requireNonNull(value, fieldName + " element"));
        }
        copy.sort(comparator);
        for (int i = 1; i < copy.size(); i++) {
            if (copy.get(i - 1).equals(copy.get(i))) {
                throw new IllegalArgumentException("duplicate " + fieldName + " declaration");
            }
        }
        return List.copyOf(copy);
    }

    public enum Knowledge {
        DECLARED,
        UNKNOWN
    }

    public enum ArtifactRequirementKind {
        PINNED_SOURCE_INPUT,
        MANDATORY_MATERIALIZATION,
        INTERMEDIATE_OUTPUT,
        FINAL_OUTPUT
    }

    public enum SandboxMode {
        UNSANDBOXED,
        SANDBOXED
    }

    /**
     * Provider-side determinism vocabulary.
     *
     * <p>Deliberately independent of the #20 render semantics: a declaration must be
     * expressible by any execution-side module without reaching into render types.
     * The Stage-1 kernel translates the authored render determinism class into this
     * vocabulary at the boundary, exactly as it does for the sandbox intent.</p>
     */
    public enum DeterminismClass {
        DETERMINISTIC,
        CONDITIONALLY_DETERMINISTIC,
        NON_DETERMINISTIC
    }

    public enum LoweringSupport {
        SUPPORTED,
        UNSUPPORTED,
        UNKNOWN,
        VISUAL_H264_TEXT_V2
    }

    public boolean supportsLowering(PhysicalPlanUnit unit) {
        return loweringSupport == LoweringSupport.VISUAL_H264_TEXT_V2
                ? TextV2.supports(unit) : mediaLowering.supports(unit);
    }

    /** The v3 field for each historical declaration remains byte-for-byte unchanged. */
    public String loweringBehaviorIdentity() {
        String base = mediaLowering.behaviorIdentity();
        return loweringSupport == LoweringSupport.VISUAL_H264_TEXT_V2
                ? base + "/visual-h264-text-v2/" + TextV2.DIGEST : base;
    }

    private static final class TextV2 {
        static final String DIGEST = digest();

        static boolean supports(PhysicalPlanUnit unit) {
            var base = MediaLoweringEnvelope.VISUAL_H264_V1;
            if (!"raster".equals(unit.operationKey())) {
                if (unit.capabilityRequirementRefs().stream().anyMatch(reference ->
                        "subtitle.rasterize".equals(reference.declaration().capabilityId().value()))) return false;
                return base.supports(unit);
            }
            var extent = unit.propagatedExtent();
            var coverage = unit.executionCoverage();
            if (!(unit.sourceRenderNodeKind() instanceof RenderNodeKind.TimedText)
                    || unit.artifactCapabilityRequest() != null || unit.pictureProcessing() != null
                    || unit.temporalWindow() != null || !unit.typedInputs().isEmpty()
                    || !unit.typedDependencies().isEmpty() || !unit.executionIntentRefs().isEmpty()
                    || unit.typedOutputs().size() != 1 || extent == null || !base.supportsRaster(extent.raster())
                    || coverage == null || !coverage.frameRate().equals(extent.frameRate())
                    || coverage.start().isLessThan(extent.start()) || coverage.end().isGreaterThan(extent.end())
                    || unit.capabilityRequirementRefs().size() != 1
                    || !"subtitle.rasterize".equals(unit.capabilityRequirementRefs().getFirst()
                            .declaration().capabilityId().value())) return false;
            var output = unit.typedOutputs().getFirst();
            return output.finalArtifactExpectations().isEmpty()
                    && output.intermediateArtifactExpectations().size() <= 1
                    && output.outputRequirements().size() <= 1
                    && output.outputRequirements().stream().noneMatch(requirement ->
                            requirement.colorDescription().isPresent() || requirement.rasterSample().isPresent());
        }

        private static String digest() {
            String name = "/" + TextV2.class.getName().replace('.', '/') + ".class";
            try (var in = TextV2.class.getResourceAsStream(name)) {
                if (in == null) throw new IllegalStateException("Missing timed-text lowering predicate");
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest
                        .getInstance("SHA-256").digest(in.readAllBytes()));
            } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException("Cannot identify timed-text lowering predicate", failure);
            }
        }
    }
}
