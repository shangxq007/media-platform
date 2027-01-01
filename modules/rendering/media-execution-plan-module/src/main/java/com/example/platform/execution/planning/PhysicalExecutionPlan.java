package com.example.platform.execution.planning;

import com.example.platform.execution.domain.ExecutionPlanId;
import com.example.platform.execution.domain.ExecutionPlanSchemaVersion;
import com.example.platform.execution.planning.ExecutionIoProjection.InputBinding;
import com.example.platform.execution.planning.ExecutionIoProjection.OutputDeclaration;
import com.example.platform.render.domain.renderplan.RenderExtent;
import com.example.platform.render.domain.renderplan.RenderNodeId;
import com.example.platform.render.domain.renderplan.RenderNodeKind;
import com.example.platform.render.domain.renderplan.RenderPlanFingerprint;
import com.example.platform.render.domain.renderplan.RenderSampleWindow;
import java.util.List;
import java.util.Objects;

/**
 * Roadmap #21 PhysicalExecutionPlan (C16) — provider-neutral structural plan.
 *
 * <p>ONE_LOGICAL_NODE_TO_ONE_PHYSICAL_PLAN_UNIT. Each unit carries typed
 * semantic structure for #22 runtime lowering: typed inputs (exact #20
 * dependency + SourceArtifact semantics), typed output declarations (#20
 * output/materialization requirements + Intermediate/Final artifact
 * expectations), typed dependencies, exact temporal sample window,
 * propagated RenderExtent and typed requirement references. NO
 * provider/worker/device/queue/availability binding. Deterministic
 * cacheability metadata is declarative structural metadata only.
 *
 * <p>ExecutionPlanId (frozen ledger REUSE_AS_CANONICAL) is plan identity,
 * independent from semantic content digest. ExecutionPlanSchemaVersion
 * carries frozen version semantics.
 */
public record PhysicalExecutionPlan(
        String formatVersion,
        ExecutionPlanId planId,
        ExecutionPlanSchemaVersion schemaVersion,
        RenderPlanFingerprint planFingerprint,
        List<PhysicalPlanUnit> units,
        RenderExtent propagatedExtent,
        PhysicalExecutionPlanDigest digest) {

    public PhysicalExecutionPlan {
        Objects.requireNonNull(formatVersion, "formatVersion");
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(schemaVersion, "schemaVersion");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        Objects.requireNonNull(units, "units");
        Objects.requireNonNull(digest, "digest");
        units = PlanningCanonicalOrder.physicalUnits(units);
    }

    public PhysicalExecutionPlan bindPictures(java.util.Map<RenderNodeId,PictureProcessing> pictures) {
        if (pictures.isEmpty()) return this;
        var bound = units.stream().map(unit -> {
            var picture = pictures.get(unit.sourceRenderNodeId());
            return picture == null ? unit : unit.withPicture(picture);
        }).toList();
        return new PhysicalExecutionPlan(formatVersion,planId,schemaVersion,planFingerprint,bound,propagatedExtent,
                PhysicalExecutionPlanDigest.compute(formatVersion,schemaVersion,bound,planFingerprint,propagatedExtent));
    }

    /**
     * One physical plan unit = exactly one logical execution node (V1).
     * Typed semantics throughout.
     */
    public record PhysicalPlanUnit(
            com.example.platform.execution.domain.ExecutionStepId stepId,
            String logicalNodeId,
            RenderNodeId sourceRenderNodeId,
            RenderNodeKind sourceRenderNodeKind,
            String operationKey,
            List<InputBinding> typedInputs,
            List<OutputDeclaration> typedOutputs,
            List<LogicalExecutionGraph.LogicalDependencyEdge> typedDependencies,
            RenderSampleWindow temporalWindow,
            com.example.platform.render.domain.renderplan.RenderExecutionCoverage executionCoverage,
            List<ExecutionIoProjection.CapabilityRequirementRef> capabilityRequirementRefs,
            List<ExecutionIoProjection.ExecutionIntentRef> executionIntentRefs,
            RenderExtent propagatedExtent,
            boolean deterministicallyCacheable,
            ArtifactCapabilityRequest artifactCapabilityRequest, PictureProcessing pictureProcessing) {

        public PhysicalPlanUnit(
                com.example.platform.execution.domain.ExecutionStepId stepId,String logicalNodeId,RenderNodeId sourceRenderNodeId,
                RenderNodeKind sourceRenderNodeKind,String operationKey,List<InputBinding> typedInputs,List<OutputDeclaration> typedOutputs,
                List<LogicalExecutionGraph.LogicalDependencyEdge> typedDependencies,RenderSampleWindow temporalWindow,
                com.example.platform.render.domain.renderplan.RenderExecutionCoverage executionCoverage,
                List<ExecutionIoProjection.CapabilityRequirementRef> capabilityRequirementRefs,
                List<ExecutionIoProjection.ExecutionIntentRef> executionIntentRefs,RenderExtent propagatedExtent,
                boolean deterministicallyCacheable,ArtifactCapabilityRequest artifactCapabilityRequest) {
            this(stepId,logicalNodeId,sourceRenderNodeId,sourceRenderNodeKind,operationKey,typedInputs,typedOutputs,
                    typedDependencies,temporalWindow,executionCoverage,capabilityRequirementRefs,executionIntentRefs,
                    propagatedExtent,deterministicallyCacheable,artifactCapabilityRequest,null);
        }
        public PhysicalPlanUnit withPicture(PictureProcessing processing) {
            return new PhysicalPlanUnit(stepId,logicalNodeId,sourceRenderNodeId,sourceRenderNodeKind,operationKey,typedInputs,
                    typedOutputs,typedDependencies,temporalWindow,executionCoverage,capabilityRequirementRefs,executionIntentRefs,
                    propagatedExtent,deterministicallyCacheable,artifactCapabilityRequest,processing);
        }

        /** Render-derived units carry no Artifact-sourced capability request. */
        public PhysicalPlanUnit(
                com.example.platform.execution.domain.ExecutionStepId stepId, String logicalNodeId,
                RenderNodeId sourceRenderNodeId, RenderNodeKind sourceRenderNodeKind, String operationKey,
                List<InputBinding> typedInputs, List<OutputDeclaration> typedOutputs,
                List<LogicalExecutionGraph.LogicalDependencyEdge> typedDependencies,
                RenderSampleWindow temporalWindow,
                com.example.platform.render.domain.renderplan.RenderExecutionCoverage executionCoverage,
                List<ExecutionIoProjection.CapabilityRequirementRef> capabilityRequirementRefs,
                List<ExecutionIoProjection.ExecutionIntentRef> executionIntentRefs,
                RenderExtent propagatedExtent, boolean deterministicallyCacheable) {
            this(stepId, logicalNodeId, sourceRenderNodeId, sourceRenderNodeKind, operationKey,
                    typedInputs, typedOutputs, typedDependencies, temporalWindow, executionCoverage,
                    capabilityRequirementRefs, executionIntentRefs, propagatedExtent,
                    deterministicallyCacheable, null);
        }

        public PhysicalPlanUnit {
            if (pictureProcessing != null && (!java.util.Set.of("decode","encode","encode-multitrack").contains(operationKey)
                    || artifactCapabilityRequest != null || !"decode".equals(operationKey) && pictureProcessing.display()!=null))
                throw new IllegalArgumentException("Invalid processing stage for a source or output picture");
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(logicalNodeId, "logicalNodeId");
            Objects.requireNonNull(sourceRenderNodeId, "sourceRenderNodeId");
            Objects.requireNonNull(sourceRenderNodeKind, "sourceRenderNodeKind");
            typedInputs = PlanningCanonicalOrder.inputBindings(typedInputs);
            typedOutputs = PlanningCanonicalOrder.outputDeclarations(typedOutputs);
            typedDependencies = PlanningCanonicalOrder.logicalEdges(typedDependencies);
            capabilityRequirementRefs = PlanningCanonicalOrder.capabilityRequirementRefs(capabilityRequirementRefs);
            executionIntentRefs = PlanningCanonicalOrder.executionIntentRefs(executionIntentRefs);
        }
    }
}
