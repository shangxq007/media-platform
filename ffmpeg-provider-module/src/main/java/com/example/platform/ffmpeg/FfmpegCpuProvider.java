package com.example.platform.ffmpeg;

import com.example.platform.execution.domain.provider.ProviderBindingPin;
import com.example.platform.execution.domain.provider.ProviderCapabilityProfile;
import com.example.platform.execution.domain.provider.ProviderCapabilityContractReference;
import com.example.platform.execution.domain.provider.ProviderCapabilitySupport;
import com.example.platform.execution.domain.provider.ProviderCapabilityProfileVersionOrDigest;
import com.example.platform.execution.domain.provider.ProviderDescriptor;
import com.example.platform.execution.domain.provider.ProviderExecutionContract;
import com.example.platform.execution.domain.provider.ProviderExecutionContractSchemaVersion;
import com.example.platform.execution.domain.provider.ProviderExecutionContractVersion;
import com.example.platform.execution.domain.provider.ProviderId;
import com.example.platform.execution.domain.provider.ProviderImplementationId;
import com.example.platform.execution.domain.provider.ProviderVersion;
import com.example.platform.execution.compatibility.ProviderStaticCompatibility;
import com.example.platform.execution.compatibility.StaticCompatibilityConstraint;
import com.example.platform.workerfabric.domain.RuntimeLifecycleKind;
import com.example.platform.workerfabric.domain.RuntimeSupportIdentifier;
import com.example.platform.workerfabric.domain.WorkerRuntimeSupportRequirement;
import com.example.platform.shared.identity.CapabilityId;
import com.example.platform.shared.identity.ContractVersion;
import com.example.platform.shared.identity.ContractVersionRange;
import com.example.platform.execution.domain.provider.ProviderImplementationContent;
import com.example.platform.execution.binding.ProviderCandidateCanonicalCodec;
import java.util.List;

/**
 * Immutable identity and exact binding for the bounded CPU-only FFmpeg provider.
 *
 * <p>One runtime (the sandboxed native ffmpeg process) serves the capability-neutral
 * transcode slice plus the typed render-planning capabilities the provider can genuinely
 * lower: {@code video.decode}, {@code render.composite} and {@code render.output}.</p>
 */
public final class FfmpegCpuProvider {

    public static final ProviderId PROVIDER_ID = ProviderId.of("ffmpeg");
    public static final ProviderImplementationId IMPLEMENTATION_ID =
            ProviderImplementationId.of("ffmpeg.cpu.native-pull.v1");
    public static final ProviderVersion VERSION = ProviderVersion.of("1.4.0");
    public static final ProviderExecutionContractVersion EXECUTION_CONTRACT_VERSION =
            ProviderExecutionContractVersion.of(1, 3);
    public static final RuntimeSupportIdentifier RUNTIME_SUPPORT_IDENTIFIER =
            RuntimeSupportIdentifier.of("ffmpeg.cpu.v1");
    public static final CapabilityId COVER_CAPABILITY = CapabilityId.of("media.cover-image");
    public static final CapabilityId THUMBNAIL_CAPABILITY = CapabilityId.of("media.thumbnail");
    public static final CapabilityId TRANSCODE_CAPABILITY = CapabilityId.of("media.transcode");
    /** #20 render-planning decode capability. */
    public static final CapabilityId VIDEO_DECODE_CAPABILITY = CapabilityId.of("video.decode");
    /** #20 render-planning visual composition capability. */
    public static final CapabilityId COMPOSITE_CAPABILITY = CapabilityId.of("render.composite");
    /** #20 render-planning output encoding capability. */
    public static final CapabilityId OUTPUT_CAPABILITY = CapabilityId.of("render.output");
    /**
     * #20 render-planning timed-text/subtitle rasterization capability.
     *
     * <p>The bounded V1 rasterizer consumes the typed {@code TimedTextMaterializationRequirement}
     * (text content, exact timing, frame, font size) and burns it into the frame stream with the
     * FFmpeg {@code drawtext} filter. The font is a declared worker execution dependency (like the
     * FFmpeg executable), never a request-supplied path.
     */
    public static final CapabilityId SUBTITLE_RASTERIZE_CAPABILITY = CapabilityId.of("subtitle.rasterize");
    public static final ContractVersionRange CAPABILITY_CONTRACT_RANGE =
            ContractVersionRange.exactly(ContractVersion.of(1, 0));

    public static final ProviderExecutionContract EXECUTION_CONTRACT =
            new ProviderExecutionContract(
                    ProviderExecutionContractSchemaVersion.of(1),
                    EXECUTION_CONTRACT_VERSION,
                    List.of(
                            new ProviderCapabilityContractReference(
                                    TRANSCODE_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(
                                    VIDEO_DECODE_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(
                                    COMPOSITE_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(
                                    OUTPUT_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(COVER_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(THUMBNAIL_CAPABILITY, CAPABILITY_CONTRACT_RANGE),
                            new ProviderCapabilityContractReference(SUBTITLE_RASTERIZE_CAPABILITY, CAPABILITY_CONTRACT_RANGE)));

    public static final ProviderStaticCompatibility STATIC_COMPATIBILITY =
            new ProviderStaticCompatibility(
                    ProviderStaticCompatibility.Knowledge.DECLARED,
                    List.of(
                            ProviderStaticCompatibility.ArtifactRequirementKind.PINNED_SOURCE_INPUT,
                            ProviderStaticCompatibility.ArtifactRequirementKind.MANDATORY_MATERIALIZATION,
                            ProviderStaticCompatibility.ArtifactRequirementKind.INTERMEDIATE_OUTPUT,
                            ProviderStaticCompatibility.ArtifactRequirementKind.FINAL_OUTPUT),
                    List.of(StaticCompatibilityConstraint.CodecId.of("h264")),
                    List.of(StaticCompatibilityConstraint.ProviderDeviceKind.CPU),
                    List.of(StaticCompatibilityConstraint.ProviderRuntimeClass.NATIVE_PROCESS,
                            StaticCompatibilityConstraint.ProviderRuntimeClass.ISOLATED_PROCESS),
                    List.of(ProviderStaticCompatibility.SandboxMode.SANDBOXED),
                    List.of(ProviderStaticCompatibility.DeterminismClass.DETERMINISTIC),
                    List.of(),
                    ProviderStaticCompatibility.LoweringSupport.VISUAL_H264_TEXT_V2,
                    com.example.platform.execution.compatibility.MediaLoweringEnvelope.VISUAL_H264_V1);

    private static final List<ProviderCapabilitySupport> SUPPORTS = EXECUTION_CONTRACT.capabilityContractReferences()
            .stream().map(ref -> ProviderCapabilitySupport.unpinned(ref.capabilityId(), ref.contractVersionRange())).toList();

    public static final ProviderImplementationContent IMPLEMENTATION = ProviderImplementationContent.packaged(
            FfmpegCpuProvider.class, "ffmpeg-provider-module", FfmpegRuntimeFiles.DISTRIBUTION_ID);
    public static final ProviderCapabilityProfileVersionOrDigest CAPABILITY_PROFILE_REFERENCE =
            IMPLEMENTATION.profile(ProviderCandidateCanonicalCodec.effectiveDeclaration(
                    EXECUTION_CONTRACT, SUPPORTS, STATIC_COMPATIBILITY));

    public static final ProviderDescriptor DESCRIPTOR = new ProviderDescriptor(
            PROVIDER_ID,
            IMPLEMENTATION_ID,
            VERSION,
            EXECUTION_CONTRACT_VERSION,
            CAPABILITY_PROFILE_REFERENCE);

    public static final ProviderCapabilityProfile CAPABILITY_PROFILE =
            new ProviderCapabilityProfile(CAPABILITY_PROFILE_REFERENCE, SUPPORTS);

    public static final ProviderBindingPin BINDING = new ProviderBindingPin(
            PROVIDER_ID,
            IMPLEMENTATION_ID,
            VERSION,
            EXECUTION_CONTRACT_VERSION,
            CAPABILITY_PROFILE_REFERENCE,
            List.of());

    public static final WorkerRuntimeSupportRequirement RUNTIME_SUPPORT_REQUIREMENT =
            new WorkerRuntimeSupportRequirement(
                    BINDING,
                    RuntimeLifecycleKind.EPHEMERAL_TASK,
                    RUNTIME_SUPPORT_IDENTIFIER);

    private FfmpegCpuProvider() {}
}
