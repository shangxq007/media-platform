package com.example.platform.execution.binding;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.timeline.semantics.effect.SourceEdgeMask;
import com.example.platform.timeline.semantics.effect.VideoTransform;

import com.example.platform.render.domain.renderplan.RenderDependency.WipeDirection;
import com.example.platform.render.domain.renderplan.RenderDependency.WipeCurve;
import com.example.platform.execution.domain.ExecutionEdgeId;
import com.example.platform.execution.domain.ExecutionInputId;
import com.example.platform.execution.domain.ExecutionOutputId;
import com.example.platform.execution.domain.ExecutionPlanId;
import com.example.platform.execution.domain.ExecutionPlanSchemaVersion;
import com.example.platform.execution.domain.ExecutionStepId;
import com.example.platform.execution.planning.CanonicalWriter;
import com.example.platform.execution.planning.ArtifactCapabilityRequest;
import com.example.platform.shared.identity.*;
import com.example.platform.contract.media.*;
import com.example.platform.execution.planning.ExecutionIoProjection.CapabilityRequirementRef;
import com.example.platform.execution.planning.ExecutionIoProjection.ExecutionIntentRef;
import com.example.platform.execution.planning.ExecutionIoProjection.InputBinding;
import com.example.platform.execution.planning.ExecutionIoProjection.OutputDeclaration;
import com.example.platform.execution.planning.LogicalExecutionGraph.LogicalDependencyEdge;
import com.example.platform.execution.planning.PhysicalExecutionPlan;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.execution.planning.PhysicalExecutionPlanDigest;
import com.example.platform.extension.domain.CapabilityRequirement;
import com.example.platform.audio.domain.mix.AudioMixInput;
import com.example.platform.render.domain.renderplan.LogicalArtifactId;
import com.example.platform.render.domain.renderplan.RenderArtifactReference;
import com.example.platform.render.domain.renderplan.RenderDependency;
import com.example.platform.render.domain.renderplan.RenderExecutionCoverage;
import com.example.platform.render.domain.renderplan.RenderExecutionRequirement;
import com.example.platform.render.domain.renderplan.RenderMaterializationRequirement;
import com.example.platform.render.domain.renderplan.TimedTextMaterializationRequirement;
import com.example.platform.render.domain.renderplan.RenderExtent;
import com.example.platform.render.domain.renderplan.RenderNodeId;
import com.example.platform.render.domain.renderplan.RenderNodeKind;
import com.example.platform.render.domain.renderplan.RenderOutputRequirement;
import com.example.platform.render.domain.renderplan.RenderOutputRole;
import com.example.platform.render.domain.renderplan.RenderPlanFingerprint;
import com.example.platform.render.domain.renderplan.RenderSampleWindow;
import com.example.platform.shared.identity.CapabilityId;
import com.example.platform.shared.identity.ContractVersion;
import com.example.platform.shared.identity.ContractVersionRange;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded V1 canonical codec for {@link PhysicalExecutionPlan} — one deterministic
 * byte form plus its exact inverse.
 *
 * <p>Bounded V1 surface: plan identity/schema/fingerprint/digest, units with typed
 * inputs, outputs, dependencies, capability requirements, execution intents, exact
 * sample window, exact execution coverage, propagated extent and the deterministic
 * cacheability flag.
 *
 * <p>Explicitly NOT representable (the durable form must never drop semantics, so
 * these fail closed with {@link UnsupportedPersistedConstructException}):
 * {@code ColorDescription} and {@code RasterSampleDescription} on output requirements,
 * and materialization variants outside the typed TIMED_TEXT requirement the bounded
 * slice actually produces. The durable form must never drop semantics, so an
 * unknown materialization variant is rejected rather than persisted lossily.
 */
public final class PhysicalExecutionPlanCanonicalCodec {

    public static final String FORMAT = "p25a.physical-execution-plan.v3";

    private PhysicalExecutionPlanCanonicalCodec() {
    }

    public static byte[] encode(PhysicalExecutionPlan plan) {
        Objects.requireNonNull(plan, "plan");
        return encodeText(plan).getBytes(StandardCharsets.UTF_8);
    }

    public static PhysicalExecutionPlan decode(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        FrameReader reader = FrameReader.of(payload);
        reader.requireTag(FORMAT);
        String formatVersion = reader.field("formatVersion");
        ExecutionPlanId planId = new ExecutionPlanId(reader.field("planId"));
        ExecutionPlanSchemaVersion schema =
                ExecutionPlanSchemaVersion.of(reader.fieldInt("schemaVersion"));
        RenderPlanFingerprint fingerprint = new RenderPlanFingerprint(reader.field("planFingerprint"));
        int unitCount = reader.listCount();
        List<PhysicalPlanUnit> units = new ArrayList<>(unitCount);
        for (int i = 0; i < unitCount; i++) {
            units.add(unit(reader.nested()));
        }
        FrameReader extentReader = reader.optionalNested();
        RenderExtent extent = extentReader == null ? null : extent(extentReader);
        PhysicalExecutionPlanDigest digest =
                new PhysicalExecutionPlanDigest(reader.field("digest"));
        if (reader.hasRemaining()) {
            throw new UnsupportedPersistedConstructException("trailing bytes after physical plan");
        }
        return new PhysicalExecutionPlan(formatVersion, planId, schema, fingerprint, units, extent, digest);
    }

    /** Lowercase SHA-256 hex of the canonical encoded plan bytes. */
    public static String digestHex(PhysicalExecutionPlan plan) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(encode(plan)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String encodeText(PhysicalExecutionPlan plan) {
        List<String> units = new ArrayList<>(plan.units().size());
        for (PhysicalPlanUnit unit : plan.units()) {
            units.add(unit(unit));
        }
        return new CanonicalWriter()
                .tag(FORMAT)
                .field("formatVersion", plan.formatVersion())
                .field("planId", plan.planId().value())
                .field("schemaVersion", Integer.toString(plan.schemaVersion().value()))
                .field("planFingerprint", plan.planFingerprint().sha256Hex())
                .list(units)
                .optional(plan.propagatedExtent() != null,
                        plan.propagatedExtent() == null ? null : extent(plan.propagatedExtent()))
                .field("digest", plan.digest().sha256Hex())
                .build();
    }

    // ---------- unit ----------

    private static String unit(PhysicalPlanUnit unit) {
        var writer = new CanonicalWriter()
                .tag("PhysicalPlanUnit")
                .field("stepId", unit.stepId().value())
                .field("logicalNodeId", unit.logicalNodeId())
                .field("sourceRenderNodeId", unit.sourceRenderNodeId().value())
                .field("sourceRenderNodeKind", unit.sourceRenderNodeKind().canonicalName())
                .field("operationKey", unit.operationKey())
                .list(unit.typedInputs().stream().map(PhysicalExecutionPlanCanonicalCodec::input).toList())
                .list(unit.typedOutputs().stream().map(PhysicalExecutionPlanCanonicalCodec::output).toList())
                .list(unit.typedDependencies().stream().map(PhysicalExecutionPlanCanonicalCodec::edge).toList())
                .optional(unit.temporalWindow() != null,
                        unit.temporalWindow() == null ? null : window(unit.temporalWindow()))
                .optional(unit.executionCoverage() != null,
                        unit.executionCoverage() == null ? null : coverage(unit.executionCoverage()))
                .list(unit.capabilityRequirementRefs().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::capabilityRef).toList())
                .list(unit.executionIntentRefs().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::intentRef).toList())
                .optional(unit.propagatedExtent() != null,
                        unit.propagatedExtent() == null ? null : extent(unit.propagatedExtent()))
                .field("deterministicallyCacheable", Boolean.toString(unit.deterministicallyCacheable()))
                .optional(unit.artifactCapabilityRequest() != null,
                        unit.artifactCapabilityRequest() == null ? null : artifactCapability(unit.artifactCapabilityRequest()));
        if (unit.pictureProcessing()!=null) writer.field("pictureProcessingV1",unit.pictureProcessing().canonical());
        return writer.build();
    }

    private static PhysicalPlanUnit unit(FrameReader reader) {
        reader.requireTag("PhysicalPlanUnit");
        ExecutionStepId stepId = new ExecutionStepId(reader.field("stepId"));
        String logicalNodeId = reader.field("logicalNodeId");
        RenderNodeId renderNodeId = new RenderNodeId(reader.field("sourceRenderNodeId"));
        RenderNodeKind kind = nodeKind(reader.field("sourceRenderNodeKind"));
        String operationKey = reader.field("operationKey");
        List<InputBinding> inputs = new ArrayList<>();
        int inputCount = reader.listCount();
        for (int i = 0; i < inputCount; i++) {
            inputs.add(input(reader.nested()));
        }
        List<OutputDeclaration> outputs = new ArrayList<>();
        int outputCount = reader.listCount();
        for (int i = 0; i < outputCount; i++) {
            outputs.add(output(reader.nested()));
        }
        List<LogicalDependencyEdge> dependencies = new ArrayList<>();
        int dependencyCount = reader.listCount();
        for (int i = 0; i < dependencyCount; i++) {
            dependencies.add(edge(reader.nested()));
        }
        FrameReader windowReader = reader.optionalNested();
        RenderSampleWindow temporalWindow = windowReader == null ? null : window(windowReader);
        FrameReader coverageReader = reader.optionalNested();
        RenderExecutionCoverage coverage = coverageReader == null ? null : coverage(coverageReader);
        List<CapabilityRequirementRef> capabilityRefs = new ArrayList<>();
        int capabilityCount = reader.listCount();
        for (int i = 0; i < capabilityCount; i++) {
            capabilityRefs.add(capabilityRef(reader.nested()));
        }
        List<ExecutionIntentRef> intentRefs = new ArrayList<>();
        int intentCount = reader.listCount();
        for (int i = 0; i < intentCount; i++) {
            intentRefs.add(intentRef(reader.nested()));
        }
        FrameReader unitExtentReader = reader.optionalNested();
        RenderExtent unitExtent = unitExtentReader == null ? null : extent(unitExtentReader);
        boolean cacheable = reader.fieldBoolean("deterministicallyCacheable");
        var capabilityReader = reader.optionalNested();
        var artifactCapability = capabilityReader == null ? null : artifactCapability(capabilityReader);
        var processing = reader.hasRemaining() ? com.example.platform.execution.planning.PictureProcessing.parse(reader.field("pictureProcessingV1")) : null;
        if (reader.hasRemaining()) throw new UnsupportedPersistedConstructException("trailing physical unit data");
        return new PhysicalPlanUnit(
                stepId, logicalNodeId, renderNodeId, kind, operationKey,
                inputs, outputs, dependencies, temporalWindow, coverage,
                capabilityRefs, intentRefs, unitExtent, cacheable, artifactCapability, processing);
    }

    private static String artifactCapability(ArtifactCapabilityRequest request) {
        var parameters = request.parameters();
        var writer = new CanonicalWriter().tag("ArtifactCapabilityRequest")
                .field("requestIdentity", request.requestIdentity()).field("capabilityId", request.capabilityId())
                .field("artifactId", request.source().artifactId().value())
                .field("contentDigest", request.source().contentDigest().canonicalValue());
        if (request.representation() != null) return writer.field("profile",request.representation().canonical()).build();
        return writer.exactTime(parameters.position().ticks(), parameters.position().timeScale())
                .field("encoding", parameters.encoding() instanceof RasterImageEncoding.Png ? "png" : "jpeg")
                .field("quality", parameters.encoding() instanceof RasterImageEncoding.Jpeg jpeg
                        ? Integer.toString(jpeg.quality().orElseThrow().value()) : "")
                .field("width", parameters.width() instanceof FrameWidth.ExplicitPixels width
                        ? Integer.toString(width.pixels()) : "native").build();
    }
    private static ArtifactCapabilityRequest artifactCapability(FrameReader reader) {
        reader.requireTag("ArtifactCapabilityRequest");
        String identity = reader.field("requestIdentity"), capability = reader.field("capabilityId");
        var source = new com.example.platform.artifact.app.ArtifactPinService.ArtifactPin(new ArtifactId(reader.field("artifactId")),
                ContentDigest.sha256(reader.field("contentDigest")));
        if ("media.transcode".equals(capability)) {
            var profile = com.example.platform.execution.planning.SourceRepresentationProfile.parse(reader.field("profile"));
            if (reader.hasRemaining()) throw new UnsupportedPersistedConstructException("trailing representation data");
            return new ArtifactCapabilityRequest(identity,capability,source,null,profile);
        }
        var position = time(reader);
        String encoding = reader.field("encoding"), quality = reader.field("quality"), width = reader.field("width");
        RasterImageEncoding format;
        if ("png".equals(encoding) && quality.isEmpty()) format = RasterImageEncoding.Png.PNG;
        else if ("jpeg".equals(encoding)) format = new RasterImageEncoding.Jpeg(new JpegQuality(Integer.parseInt(quality)));
        else throw new UnsupportedPersistedConstructException("unsupported raster encoding");
        FrameWidth frameWidth = "native".equals(width) ? FrameWidth.Native.NATIVE : new FrameWidth.ExplicitPixels(Integer.parseInt(width));
        if (reader.hasRemaining()) throw new UnsupportedPersistedConstructException("trailing capability request data");
        return new ArtifactCapabilityRequest(identity, capability, source, new MediaFrameExtractParametersV1(position, format, frameWidth));
    }

    // ---------- inputs / outputs / dependencies ----------

    private static String input(InputBinding binding) {
        return new CanonicalWriter()
                .tag("InputBinding")
                .field("inputId", binding.inputId().value())
                .field("consumerLogicalNodeId", binding.consumerLogicalNodeId())
                .optional(binding.consumerStepId() != null,
                        binding.consumerStepId() == null ? null : binding.consumerStepId().value())
                .optional(binding.consumerRenderNodeId() != null,
                        binding.consumerRenderNodeId() == null ? null : binding.consumerRenderNodeId().value())
                .optional(binding.producerLogicalNodeId() != null, binding.producerLogicalNodeId())
                .optional(binding.producerStepId() != null,
                        binding.producerStepId() == null ? null : binding.producerStepId().value())
                .optional(binding.producerRenderNodeId() != null,
                        binding.producerRenderNodeId() == null ? null : binding.producerRenderNodeId().value())
                .optional(binding.dependencyVariant() != null,
                        binding.dependencyVariant() == null
                                ? null : dependency(binding.dependencyVariant()))
                .optional(binding.sourceArtifact() != null,
                        binding.sourceArtifact() == null ? null : sourceArtifact(binding.sourceArtifact()))
                .optional(binding.requiredSampleWindow() != null,
                        binding.requiredSampleWindow() == null
                                ? null : window(binding.requiredSampleWindow()))
                .build();
    }

    private static InputBinding input(FrameReader reader) {
        reader.requireTag("InputBinding");
        ExecutionInputId inputId = new ExecutionInputId(reader.field("inputId"));
        String consumerLogicalNodeId = reader.field("consumerLogicalNodeId");
        String consumerStepId = reader.optional();
        String consumerRenderNodeId = reader.optional();
        String producerLogicalNodeId = reader.optional();
        String producerStepId = reader.optional();
        String producerRenderNodeId = reader.optional();
        FrameReader dependencyReader = reader.optionalNested();
        RenderDependency dependency = dependencyReader == null ? null : dependency(dependencyReader);
        FrameReader sourceReader = reader.optionalNested();
        RenderArtifactReference.SourceArtifact source =
                sourceReader == null ? null : sourceArtifact(sourceReader);
        FrameReader windowReader = reader.optionalNested();
        RenderSampleWindow window = windowReader == null ? null : window(windowReader);
        return new InputBinding(
                inputId,
                consumerLogicalNodeId,
                consumerStepId == null ? null : new ExecutionStepId(consumerStepId),
                consumerRenderNodeId == null ? null : new RenderNodeId(consumerRenderNodeId),
                producerLogicalNodeId,
                producerStepId == null ? null : new ExecutionStepId(producerStepId),
                producerRenderNodeId == null ? null : new RenderNodeId(producerRenderNodeId),
                dependency,
                source,
                window);
    }

    private static String output(OutputDeclaration declaration) {
        return new CanonicalWriter()
                .tag("OutputDeclaration")
                .field("outputId", declaration.outputId().value())
                .field("logicalNodeId", declaration.logicalNodeId())
                .field("sourceRenderNodeId", declaration.sourceRenderNodeId().value())
                .list(declaration.outputRequirements().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::outputRequirement).toList())
                .list(declaration.materializationRequirements().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::materialization).toList())
                .list(declaration.intermediateArtifactExpectations().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::intermediateArtifact).toList())
                .list(declaration.finalArtifactExpectations().stream()
                        .map(PhysicalExecutionPlanCanonicalCodec::finalArtifact).toList())
                .build();
    }

    private static OutputDeclaration output(FrameReader reader) {
        reader.requireTag("OutputDeclaration");
        ExecutionOutputId outputId = new ExecutionOutputId(reader.field("outputId"));
        String logicalNodeId = reader.field("logicalNodeId");
        RenderNodeId renderNodeId = new RenderNodeId(reader.field("sourceRenderNodeId"));
        List<RenderOutputRequirement> requirements = new ArrayList<>();
        int requirementCount = reader.listCount();
        for (int i = 0; i < requirementCount; i++) {
            requirements.add(outputRequirement(reader.nested()));
        }
        int materializationCount = reader.listCount();
        List<RenderMaterializationRequirement> materializations = new ArrayList<>(materializationCount);
        for (int i = 0; i < materializationCount; i++) {
            materializations.add(materialization(reader.text()));
        }
        List<RenderArtifactReference.IntermediateArtifactExpectation> intermediates = new ArrayList<>();
        int intermediateCount = reader.listCount();
        for (int i = 0; i < intermediateCount; i++) {
            intermediates.add(intermediateArtifact(reader.nested()));
        }
        List<RenderArtifactReference.FinalArtifactExpectation> finals = new ArrayList<>();
        int finalCount = reader.listCount();
        for (int i = 0; i < finalCount; i++) {
            finals.add(finalArtifact(reader.nested()));
        }
        return new OutputDeclaration(
                outputId, logicalNodeId, renderNodeId, requirements, materializations,
                intermediates, finals);
    }

    static String edge(LogicalDependencyEdge edge) {
        return new CanonicalWriter()
                .tag("LogicalDependencyEdge")
                .field("edgeId", edge.edgeId().value())
                .field("producerLogicalNodeId", edge.producerLogicalNodeId())
                .field("consumerLogicalNodeId", edge.consumerLogicalNodeId())
                .field("producerRenderNodeId", edge.producerRenderNodeId().value())
                .field("consumerRenderNodeId", edge.consumerRenderNodeId().value())
                .field("dependency", dependency(edge.dependencyVariant()))
                .build();
    }

    static LogicalDependencyEdge edge(FrameReader reader) {
        reader.requireTag("LogicalDependencyEdge");
        return new LogicalDependencyEdge(
                new ExecutionEdgeId(reader.field("edgeId")),
                reader.field("producerLogicalNodeId"),
                reader.field("consumerLogicalNodeId"),
                new RenderNodeId(reader.field("producerRenderNodeId")),
                new RenderNodeId(reader.field("consumerRenderNodeId")),
                dependency(reader.fieldNested("dependency")));
    }

    // ---------- requirement refs ----------

    private static String capabilityRef(CapabilityRequirementRef reference) {
        CapabilityRequirement requirement = reference.declaration();
        List<String> alternatives = requirement.alternatives().stream()
                .map(CapabilityId::value)
                .toList();
        return new CanonicalWriter()
                .tag("CapabilityRequirementRef")
                .field("capabilityId", requirement.capabilityId().value())
                .field("range", range(requirement.contractRange()))
                .field("required", Boolean.toString(requirement.required()))
                .list(alternatives)
                .build();
    }

    private static CapabilityRequirementRef capabilityRef(FrameReader reader) {
        reader.requireTag("CapabilityRequirementRef");
        CapabilityId capabilityId = CapabilityId.of(reader.field("capabilityId"));
        ContractVersionRange range = range(reader.fieldNested("range"));
        boolean required = reader.fieldBoolean("required");
        int count = reader.listCount();
        List<CapabilityId> alternatives = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            alternatives.add(CapabilityId.of(reader.text()));
        }
        return new CapabilityRequirementRef(
                CapabilityRequirement.of(capabilityId, range, required, alternatives));
    }

    private static String intentRef(ExecutionIntentRef reference) {
        RenderExecutionRequirement requirement = reference.declaration();
        return new CanonicalWriter()
                .tag("ExecutionIntentRef")
                .field("gpu", requirement.gpu().name())
                .field("determinism", requirement.determinism().name())
                .field("sandboxedIntent", Boolean.toString(requirement.sandboxedIntent()))
                .build();
    }

    private static ExecutionIntentRef intentRef(FrameReader reader) {
        reader.requireTag("ExecutionIntentRef");
        RenderExecutionRequirement.GpuRequirement gpu = enumValue(
                RenderExecutionRequirement.GpuRequirement.class, reader.field("gpu"));
        RenderExecutionRequirement.RenderDeterminismClass determinism = enumValue(
                RenderExecutionRequirement.RenderDeterminismClass.class, reader.field("determinism"));
        boolean sandboxed = reader.fieldBoolean("sandboxedIntent");
        return new ExecutionIntentRef(new RenderExecutionRequirement(gpu, determinism, sandboxed));
    }

    // ---------- materialization requirements ----------

    private static final ObjectMapper MATERIALIZATION_MAPPER = new ObjectMapper()
            .addMixIn(TimedTextMaterializationRequirement.class, LegacyTimedTextShape.class);

    private abstract static class LegacyTimedTextShape {
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        abstract Object subtitleCue();
    }

    private record MaterializationEnvelope(String variant, Object payload) {
    }

    /**
     * Persists the typed materialization WHAT the bounded slice produces. The
     * payload is the canonical Jackson form of the concrete requirement; the
     * envelope keeps the variant discriminator explicit so an unknown kind can
     * never be decoded as the wrong type.
     */
    private static String materialization(RenderMaterializationRequirement requirement) {
        if (!(requirement instanceof TimedTextMaterializationRequirement timedText)) {
            throw new UnsupportedPersistedConstructException(
                    "RenderMaterializationRequirement variant " + requirement.variantKey());
        }
        try {
            return MATERIALIZATION_MAPPER.writeValueAsString(
                    new MaterializationEnvelope(requirement.variantKey(), timedText));
        } catch (JsonProcessingException failure) {
            throw new UnsupportedPersistedConstructException(
                    "RenderMaterializationRequirement variant " + requirement.variantKey());
        }
    }

    private static RenderMaterializationRequirement materialization(String encoded) {
        try {
            JsonNode root = MATERIALIZATION_MAPPER.readTree(encoded);
            String variant = root == null ? "" : root.path("variant").asText();
            if ("TIMED_TEXT".equals(variant)) {
                return MATERIALIZATION_MAPPER.treeToValue(
                        root.get("payload"), TimedTextMaterializationRequirement.class);
            }
            throw new UnsupportedPersistedConstructException(
                    "RenderMaterializationRequirement variant " + variant);
        } catch (JsonProcessingException failure) {
            throw new UnsupportedPersistedConstructException("RenderMaterializationRequirement");
        }
    }

    // ---------- render value types ----------

    private static String outputRequirement(RenderOutputRequirement requirement) {
        if (requirement.colorDescription().isPresent()) {
            throw new UnsupportedPersistedConstructException("ColorDescription");
        }
        if (requirement.rasterSample().isPresent()) {
            throw new UnsupportedPersistedConstructException("RasterSampleDescription");
        }
        return new CanonicalWriter()
                .tag("RenderOutputRequirement")
                .field("role", requirement.role().name())
                .build();
    }

    private static RenderOutputRequirement outputRequirement(FrameReader reader) {
        reader.requireTag("RenderOutputRequirement");
        return RenderOutputRequirement.of(
                enumValue(RenderOutputRole.class, reader.field("role")));
    }

    private static String sourceArtifact(RenderArtifactReference.SourceArtifact source) {
        return new CanonicalWriter()
                .tag("SourceArtifact")
                .field("artifactId", source.artifactId().value())
                .field("contentDigest", source.contentDigest().value())
                .build();
    }

    private static RenderArtifactReference.SourceArtifact sourceArtifact(FrameReader reader) {
        reader.requireTag("SourceArtifact");
        return new RenderArtifactReference.SourceArtifact(
                new ArtifactId(reader.field("artifactId")),
                ContentDigest.sha256(reader.field("contentDigest")));
    }

    private static String intermediateArtifact(
            RenderArtifactReference.IntermediateArtifactExpectation expectation) {
        return new CanonicalWriter()
                .tag("IntermediateArtifactExpectation")
                .field("logicalId", expectation.logicalId().value())
                .field("role", expectation.role().name())
                .build();
    }

    private static RenderArtifactReference.IntermediateArtifactExpectation intermediateArtifact(
            FrameReader reader) {
        reader.requireTag("IntermediateArtifactExpectation");
        return new RenderArtifactReference.IntermediateArtifactExpectation(
                new LogicalArtifactId(reader.field("logicalId")),
                enumValue(RenderOutputRole.class, reader.field("role")));
    }

    private static String finalArtifact(RenderArtifactReference.FinalArtifactExpectation expectation) {
        return new CanonicalWriter()
                .tag("FinalArtifactExpectation")
                .field("role", expectation.role().name())
                .build();
    }

    private static RenderArtifactReference.FinalArtifactExpectation finalArtifact(FrameReader reader) {
        reader.requireTag("FinalArtifactExpectation");
        return new RenderArtifactReference.FinalArtifactExpectation(
                enumValue(RenderOutputRole.class, reader.field("role")));
    }

    // ---------- typed dependencies ----------

    private static String dependency(RenderDependency dependency) {
        CanonicalWriter writer = new CanonicalWriter().tag("RenderDependency");
        if (dependency instanceof RenderDependency.DecodedFrames) {
            return writer.field("variant", "DECODED_FRAMES").build();
        }
        if (dependency instanceof RenderDependency.EffectInput) {
            return writer.field("variant", "EFFECT_INPUT").build();
        }
        if (dependency instanceof RenderDependency.AudioInput audio) {
            return writer.field("variant", "AUDIO_INPUT")
                    .field("trackId", audio.mixInput().trackId())
                    .field("clipId", audio.mixInput().clipId())
                    .build();
        }
        if (dependency instanceof RenderDependency.SubtitleRaster) {
            return writer.field("variant", "SUBTITLE_RASTER").build();
        }
        if (dependency instanceof RenderDependency.CompositeInput) {
            return writer.field("variant", "COMPOSITE_INPUT").build();
        }
        if (dependency instanceof RenderDependency.TimedCompositeInput timed) {
            return writer.field("variant", "TIMED_COMPOSITE_INPUT")
                    .field("start", timed.start().toString()).field("end", timed.end().toString()).build();
        }
        if (dependency instanceof RenderDependency.TimedTrackInput timed) {
            writer.field("variant", timed.fades().hasCrossfade() ? "TIMED_TRACK_AUDIO_CROSSFADE_V1"
                    : timed.fades().active() ? "TIMED_TRACK_AUDIO_FADES_V1"
                    : timed.gainKeys().isPresent() ? "TIMED_TRACK_GAIN_V1"
                    : timed.scaleKeys().isPresent() ? "TIMED_TRACK_SCALE_V1"
                    : timed.positionKeys().isPresent() ? "TIMED_TRACK_POSITION_V1"
                    : timed.opacityKeys().isPresent() ? "TIMED_TRACK_OPACITY_V1" : "TIMED_TRACK_INPUT")
                    .field("start", timed.start().toString()).field("end", timed.end().toString())
                    .field("layer", Integer.toString(timed.layer())).field("audio", Boolean.toString(timed.audio()))
                    .field("gain", Double.toString(timed.gainLinear())).field("mute", Boolean.toString(timed.muted()))
                    .field("balance", Double.toString(timed.balanceValue()))
                    .field("tx", Integer.toString(timed.transform().positionXMicros()))
                    .field("ty", Integer.toString(timed.transform().positionYMicros()))
                    .field("sx", Integer.toString(timed.transform().scaleXMicros()))
                    .field("sy", Integer.toString(timed.transform().scaleYMicros()))
                    .field("rot", Integer.toString(timed.transform().rotationMicroDegrees()))
                    .field("cl", Integer.toString(timed.transform().cropLeftMicros()))
                    .field("cr", Integer.toString(timed.transform().cropRightMicros()))
                    .field("ct", Integer.toString(timed.transform().cropTopMicros()))
                    .field("cb", Integer.toString(timed.transform().cropBottomMicros()))
                    .field("opacity", Integer.toString(timed.transform().opacityMicros()));
            if (timed.transform().pivot() != null) writer.field("pivot", timed.transform().pivot().samples());
            writer.field("brightness", Double.toString(timed.effect().brightness()))
                    .field("contrast", Double.toString(timed.effect().contrast()))
                    .field("saturation", Double.toString(timed.effect().saturation()))
                    .field("grayscale", Boolean.toString(timed.effect().grayscale()))
                    .field("fadeIn", Double.toString(timed.effect().fadeInSeconds()))
                    .field("fadeOut", Double.toString(timed.effect().fadeOutSeconds()))
                    .field("effectEnabled", Boolean.toString(timed.effect().enabled()));
            timed.effect().mask().ifPresent(mask -> writer.field("sourceMask", mask.samples()));
            if (timed.effect().blurRadiusPixels() != 0) {
                writer.field("sourceBoxBlurRadius", Integer.toString(timed.effect().blurRadiusPixels()));
            }
            timed.effect().animation().ifPresent(a -> writer.field("pictureChannels", a.samples()));
            if (!timed.effect().layer().equals(PictureLayer.NORMAL)) writer.field("pictureLayer", timed.effect().layer().samples());
            writer.field("authoredStart", timed.authoredStart().toString())
                    .field("authoredEnd", timed.authoredEnd().toString())
                    .optional(timed.dissolve().isPresent(), timed.dissolve().map(dissolve -> {
                            var transition = new CanonicalWriter().tag(switch (dissolve.wipeDirection()) {
                                case null -> "Dissolve";
                                case LEFT_TO_RIGHT -> "WipeLeftToRight";
                                case RIGHT_TO_LEFT -> "WipeRightToLeft";
                                case TOP_TO_BOTTOM -> "WipeTopToBottom";
                                case BOTTOM_TO_TOP -> "WipeBottomToTop";
                                case PUSH_LEFT -> "PushLeft";
                                case PUSH_RIGHT -> "PushRight";
                                case PUSH_UP -> "PushUp";
                                case PUSH_DOWN -> "PushDown";
                            })
                                    .field("transitionId", dissolve.transitionId())
                                    .field("outgoingClipId", dissolve.outgoingClipId())
                                    .field("incomingClipId", dissolve.incomingClipId())
                                    .field("duration", dissolve.duration().toString());
                            if (dissolve.wipeCurve() != WipeCurve.LINEAR) {
                                transition.field("wipeCurve", dissolve.wipeCurve().name());
                            }
                            return transition.build();
                        }).orElse(null));
            if (timed.fades().active()) {
                writer.field("audioFadeIn", timed.fades().in().toString())
                        .field("audioFadeOut", timed.fades().out().toString());
                if (timed.fades().hasCrossfade()) {
                    writer.field("crossfadeIn", timed.fades().crossfadeIn().toString())
                            .field("crossfadeOut", timed.fades().crossfadeOut().toString());
                }
                writer.field("gainEnvelope", timed.gainKeys().map(RenderDependency.GainRamp::canonicalSamples).orElse(""));
            } else {
                timed.gainKeys().ifPresent(g -> writer.field("gainEnvelope", g.canonicalSamples()));
            }
            if (timed.scaleKeys().isPresent()) {
                writer.field("scales", timed.scaleKeys().get().canonicalSamples())
                        .field("hasPosition", Boolean.toString(timed.positionKeys().isPresent()));
                timed.positionKeys().ifPresent(p -> writer.field("positions", p.canonicalSamples()));
                writer.field("hasOpacity", Boolean.toString(timed.opacityKeys().isPresent()));
            } else {
                timed.positionKeys().ifPresent(p -> writer.field("positions", p.canonicalSamples())
                        .field("hasOpacity", Boolean.toString(timed.opacityKeys().isPresent())));
            }
            timed.opacityKeys().ifPresent(k -> {
                if (k.multiKey()) writer.field("opacitySamples", k.samples().canonicalSamples());
                else writer.field("firstTime", k.firstTime().toString()).field("firstValue", Double.toString(k.firstValue()))
                    .field("lastTime", k.lastTime().toString()).field("lastValue", Double.toString(k.lastValue()));
            });
            if (timed.outgoingWipeDuration().ticks() > 0) {
                writer.field("outgoingWipeDuration", timed.outgoingWipeDuration().toString());
                if (timed.outgoingWipeDirection() != WipeDirection.LEFT_TO_RIGHT || timed.outgoingWipeCurve() != WipeCurve.LINEAR) {
                    writer.field("outgoingWipeDirection", timed.outgoingWipeDirection().name());
                }
                if (timed.outgoingWipeCurve() != WipeCurve.LINEAR) {
                    writer.field("outgoingWipeCurve", timed.outgoingWipeCurve().name());
                }
            }
            return writer.build();
        }
        throw new UnsupportedPersistedConstructException(
                "RenderDependency " + dependency.getClass().getName());
    }

    private static RenderDependency dependency(FrameReader reader) {
        reader.requireTag("RenderDependency");
        String variant = reader.field("variant");
        return switch (variant) {
            case "DECODED_FRAMES" -> new RenderDependency.DecodedFrames();
            case "EFFECT_INPUT" -> new RenderDependency.EffectInput();
            case "AUDIO_INPUT" -> new RenderDependency.AudioInput(
                    AudioMixInput.of(reader.field("trackId"), reader.field("clipId")));
            case "SUBTITLE_RASTER" -> new RenderDependency.SubtitleRaster();
            case "COMPOSITE_INPUT" -> new RenderDependency.CompositeInput();
            case "TIMED_COMPOSITE_INPUT" -> new RenderDependency.TimedCompositeInput(
                    MediaTime.parse(reader.field("start")), MediaTime.parse(reader.field("end")));
            case "TIMED_TRACK_INPUT", "TIMED_TRACK_OPACITY_V1", "TIMED_TRACK_POSITION_V1", "TIMED_TRACK_SCALE_V1", "TIMED_TRACK_GAIN_V1", "TIMED_TRACK_AUDIO_FADES_V1",
                    "TIMED_TRACK_AUDIO_CROSSFADE_V1" -> readTimedTrack(reader, variant);
            default -> throw new UnsupportedPersistedConstructException("RenderDependency " + variant);
        };
    }

    private static RenderDependency.TimedTrackInput readTimedTrack(FrameReader reader, String variant) {
        var start = MediaTime.parse(reader.field("start"));
        var end = MediaTime.parse(reader.field("end"));
        int layer = Integer.parseInt(reader.field("layer"));
        boolean audio = reader.fieldBoolean("audio");
        var gain = com.example.platform.audio.domain.mix.AudioGain.of(Double.parseDouble(reader.field("gain")));
        var mute = com.example.platform.audio.domain.mix.AudioMute.of(reader.fieldBoolean("mute"));
        var balance = com.example.platform.audio.domain.mix.StereoBalance.of(Double.parseDouble(reader.field("balance")));
        var transform = new VideoTransform(
                Integer.parseInt(reader.field("tx")), Integer.parseInt(reader.field("ty")),
                Integer.parseInt(reader.field("sx")), Integer.parseInt(reader.field("sy")),
                Integer.parseInt(reader.field("rot")), Integer.parseInt(reader.field("cl")),
                Integer.parseInt(reader.field("cr")), Integer.parseInt(reader.field("ct")),
                Integer.parseInt(reader.field("cb")), Integer.parseInt(reader.field("opacity")),
                reader.optionalField("pivot").map(VideoTransform.Pivot::parseSamples).orElse(null));
        var effect = new com.example.platform.render.domain.renderplan.VideoEffectSpec(
                Double.parseDouble(reader.field("brightness")), Double.parseDouble(reader.field("contrast")),
                Double.parseDouble(reader.field("saturation")), reader.fieldBoolean("grayscale"),
                Double.parseDouble(reader.field("fadeIn")), Double.parseDouble(reader.field("fadeOut")),
                reader.fieldBoolean("effectEnabled"), reader.optionalField("sourceMask").map(SourceEdgeMask::parseSamples),
                reader.optionalField("sourceBoxBlurRadius").map(Integer::parseInt).orElse(0),
                reader.optionalField("pictureChannels").map(com.example.platform.timeline.semantics.effect.PictureAnimation::parseSamples),
                reader.optionalField("pictureLayer").map(PictureLayer::parseSamples).orElse(PictureLayer.NORMAL));
        var authoredStart = MediaTime.parse(reader.field("authoredStart"));
        var authoredEnd = MediaTime.parse(reader.field("authoredEnd"));
        var dissolve = dissolve(reader.optionalNested());
        var fades = RenderDependency.AudioFades.NONE;
        boolean crossfaded = variant.equals("TIMED_TRACK_AUDIO_CROSSFADE_V1");
        boolean faded = crossfaded || variant.equals("TIMED_TRACK_AUDIO_FADES_V1");
        if (faded) {
            String in = reader.field("audioFadeIn");
            String out = reader.field("audioFadeOut");
            fades = crossfaded ? RenderDependency.AudioFades.parse(in, out, reader.field("crossfadeIn"), reader.field("crossfadeOut"))
                    : RenderDependency.AudioFades.parse(in, out);
            if (!fades.active() || crossfaded != fades.hasCrossfade()) {
                throw new IllegalArgumentException("Audio envelope dependency must have the declared active edges");
            }
        }
        String samples = faded || variant.equals("TIMED_TRACK_GAIN_V1") ? reader.field("gainEnvelope") : "";
        if (samples.isEmpty() && variant.equals("TIMED_TRACK_GAIN_V1")) {
            throw new IllegalArgumentException("Gain dependency must have an envelope");
        }
        var gains = samples.isEmpty() ? Optional.<RenderDependency.GainRamp>empty()
                : Optional.of(RenderDependency.GainRamp.parseSamples(samples));
        var animation = timedAutomation(reader, variant);
        var outgoingWipe = reader.hasRemaining() ? MediaTime.parse(reader.field("outgoingWipeDuration")) : MediaTime.ZERO;
        return new RenderDependency.TimedTrackInput(start, end, layer, audio, gain, mute, balance, transform,
                effect, authoredStart, authoredEnd, dissolve, animation.opacity(), animation.positions(), animation.scales(), gains, fades,
                outgoingWipe, reader.hasRemaining() ? WipeDirection.valueOf(reader.field("outgoingWipeDirection"))
                        : WipeDirection.LEFT_TO_RIGHT, reader.hasRemaining() ? WipeCurve.valueOf(reader.field("outgoingWipeCurve"))
                        : WipeCurve.LINEAR);
    }

    private static TimedAutomation timedAutomation(FrameReader reader, String variant) {
        boolean scaled = variant.equals("TIMED_TRACK_SCALE_V1");
        var scales = scaled ? Optional.of(RenderDependency.ScaleRamp.parseSamples(reader.field("scales")))
                : Optional.<RenderDependency.ScaleRamp>empty();
        boolean positioned = variant.equals("TIMED_TRACK_POSITION_V1") || (scaled && reader.fieldBoolean("hasPosition"));
        var positions = positioned ? Optional.of(RenderDependency.PositionRamp.parseSamples(reader.field("positions")))
                : Optional.<RenderDependency.PositionRamp>empty();
        boolean opaque = variant.equals("TIMED_TRACK_OPACITY_V1") || ((scaled || positioned) && reader.fieldBoolean("hasOpacity"));
        var opacity = opaque ? Optional.of(readOpacity(reader)) : Optional.<RenderDependency.OpacityRamp>empty();
        return new TimedAutomation(opacity, positions, scales);
    }

    private static RenderDependency.OpacityRamp readOpacity(FrameReader reader) {
        return switch (reader.text()) {
            case "firstTime" -> new RenderDependency.OpacityRamp(MediaTime.parse(reader.text()),
                    Double.parseDouble(reader.field("firstValue")), MediaTime.parse(reader.field("lastTime")),
                    Double.parseDouble(reader.field("lastValue")));
            case "opacitySamples" -> new RenderDependency.OpacityRamp(
                    com.example.platform.timeline.semantics.effect.OpacityKeys.parseSamples(reader.text()));
            default -> throw new IllegalArgumentException("Unrecognized opacity sample field");
        };
    }

    private record TimedAutomation(Optional<RenderDependency.OpacityRamp> opacity,
            Optional<RenderDependency.PositionRamp> positions, Optional<RenderDependency.ScaleRamp> scales) {}

    private static Optional<RenderDependency.Dissolve> dissolve(FrameReader reader) {
        if (reader == null) return Optional.empty();
        String kind = reader.text();
        var direction = switch (kind) {
            case "Dissolve" -> null;
            case "WipeLeftToRight" -> WipeDirection.LEFT_TO_RIGHT;
            case "WipeRightToLeft" -> WipeDirection.RIGHT_TO_LEFT;
            case "WipeTopToBottom" -> WipeDirection.TOP_TO_BOTTOM;
            case "WipeBottomToTop" -> WipeDirection.BOTTOM_TO_TOP;
            case "PushLeft" -> WipeDirection.PUSH_LEFT;
            case "PushRight" -> WipeDirection.PUSH_RIGHT;
            case "PushUp" -> WipeDirection.PUSH_UP;
            case "PushDown" -> WipeDirection.PUSH_DOWN;
            default -> throw new UnsupportedPersistedConstructException("unsupported video transition " + kind);
        };
        var value = new RenderDependency.Dissolve(reader.field("transitionId"),
                reader.field("outgoingClipId"), reader.field("incomingClipId"),
                MediaTime.parse(reader.field("duration")), direction,
                reader.hasRemaining() ? WipeCurve.valueOf(reader.field("wipeCurve")) : WipeCurve.LINEAR);
        if (reader.hasRemaining()) {
            throw new UnsupportedPersistedConstructException("trailing video transition data");
        }
        return Optional.of(value);
    }

    // ---------- exact time / extent / node kind ----------

    private static String extent(RenderExtent extent) {
        return new CanonicalWriter().tag("RenderExtent")
                .scalar(time("RenderTiming", extent.start(), extent.end(), extent.frameRate()))
                .exactLong(extent.raster().width()).exactLong(extent.raster().height()).build();
    }

    private static RenderExtent extent(FrameReader reader) {
        reader.requireTag("RenderExtent");
        FrameReader timing = reader.nested();
        timing.requireTag("RenderTiming");
        MediaTime start = time(timing);
        MediaTime end = time(timing);
        FrameRate rate = frameRate(timing);
        return new RenderExtent(start, end, rate, new com.example.platform.render.domain.renderplan.RenderRaster(
                Math.toIntExact(reader.exactLong()), Math.toIntExact(reader.exactLong())));
    }

    private static String window(RenderSampleWindow window) {
        if (!window.retimed() && !window.mappedPresentation()) {
            return time("RenderSampleWindow", window.start(), window.end(), window.frameRate());
        }
        var writer = new CanonicalWriter().tag("RenderSampleWindow")
                .exactLong(window.start().ticks()).exactLong(window.start().timeScale())
                .exactLong(window.end().ticks()).exactLong(window.end().timeScale())
                .exactLong(exact(window.frameRate().numerator())).exactLong(window.frameRate().denominator())
                .exactLong(window.sourceRate().numerator())
                .exactLong(window.sourceRate().denominator());
        if (window.mappedPresentation()) {
            writer.field("direction", window.direction().name());
            window.holdDuration().ifPresent(hold -> writer.field("hold", hold.ticks() + "/" + hold.timeScale()));
        }
        window.audioTrim().ifPresent(trim -> writer.exactLong(trim.start().ticks()).exactLong(trim.start().timeScale())
                .exactLong(trim.end().ticks()).exactLong(trim.end().timeScale()));
        return writer.build();
    }

    private static RenderSampleWindow window(FrameReader reader) {
        reader.requireTag("RenderSampleWindow");
        MediaTime start = time(reader);
        MediaTime end = time(reader);
        FrameRate rate = frameRate(reader);
        if (!reader.hasRemaining()) return new RenderSampleWindow(start, end, rate);
        var speed = new com.example.platform.timeline.semantics.clip.MediaClip.Rational(reader.exactLong(), reader.exactLong());
        var direction = reader.optionalField("direction")
                .map(com.example.platform.timeline.semantics.temporal.PlaybackDirection::valueOf)
                .orElse(com.example.platform.timeline.semantics.temporal.PlaybackDirection.FORWARD);
        var hold = reader.optionalField("hold").map(MediaTime::parse);
        return new RenderSampleWindow(start, end, rate, speed, reader.hasRemaining()
                ? java.util.Optional.of(new RenderSampleWindow.AudioTrim(time(reader), time(reader)))
                : java.util.Optional.empty(), direction, hold);
    }

    private static String coverage(RenderExecutionCoverage coverage) {
        return time("RenderExecutionCoverage", coverage.start(), coverage.end(), coverage.frameRate());
    }

    private static RenderExecutionCoverage coverage(FrameReader reader) {
        reader.requireTag("RenderExecutionCoverage");
        MediaTime start = time(reader);
        MediaTime end = time(reader);
        return new RenderExecutionCoverage(start, end, frameRate(reader));
    }

    private static String time(String tag, MediaTime start, MediaTime end, FrameRate frameRate) {
        return new CanonicalWriter()
                .tag(tag)
                .exactLong(start.ticks())
                .exactLong(start.timeScale())
                .exactLong(end.ticks())
                .exactLong(end.timeScale())
                .exactLong(exact(frameRate.numerator()))
                .exactLong(frameRate.denominator())
                .build();
    }

    private static MediaTime time(FrameReader reader) {
        return MediaTime.ofTicks(reader.exactLong(), reader.exactLong());
    }

    private static FrameRate frameRate(FrameReader reader) {
        return FrameRate.of(java.math.BigInteger.valueOf(reader.exactLong()), reader.exactLong());
    }

    private static long exact(java.math.BigInteger value) {
        try {
            return value.longValueExact();
        } catch (ArithmeticException overflow) {
            throw new UnsupportedPersistedConstructException("frame rate numerator out of range");
        }
    }

    private static String range(ContractVersionRange range) {
        return new CanonicalWriter()
                .tag("ContractVersionRange")
                .exactLong(range.min().major())
                .exactLong(range.min().minor())
                .exactLong(range.max().major())
                .exactLong(range.max().minor())
                .build();
    }

    private static ContractVersionRange range(FrameReader reader) {
        reader.requireTag("ContractVersionRange");
        ContractVersion min = ContractVersion.of(reader.exactInt(), reader.exactInt());
        ContractVersion max = ContractVersion.of(reader.exactInt(), reader.exactInt());
        return ContractVersionRange.between(min, max);
    }

    private static RenderNodeKind nodeKind(String canonicalName) {
        return switch (canonicalName) {
            case "SOURCE" -> new RenderNodeKind.Source();
            case "DECODE" -> new RenderNodeKind.Decode();
            case "TRANSFORM" -> new RenderNodeKind.Transform();
            case "EFFECT" -> new RenderNodeKind.Effect();
            case "TRANSITION" -> new RenderNodeKind.Transition();
            case "AUDIO_PROCESS" -> new RenderNodeKind.AudioProcess();
            case "AUDIO_MIX" -> new RenderNodeKind.AudioMix();
            case "TIMED_TEXT" -> new RenderNodeKind.TimedText();
            case "COMPOSITE" -> new RenderNodeKind.Composite();
            case "COLOR_TRANSFORM" -> new RenderNodeKind.ColorTransform();
            case "MUX" -> new RenderNodeKind.Mux();
            case "OUTPUT" -> new RenderNodeKind.Output();
            default -> throw new UnsupportedPersistedConstructException("RenderNodeKind " + canonicalName);
        };
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String name) {
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException failure) {
            throw new UnsupportedPersistedConstructException(type.getSimpleName() + " value " + name);
        }
    }
}
