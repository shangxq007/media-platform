package com.example.platform.operation.application;

import com.example.platform.operation.batch.BatchStepDescriptor;
import com.example.platform.operation.batch.OperationBatchPlan;
import com.example.platform.operation.batch.VersionedAggregateRef;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.operation.operation.OperationParameters.ReplaceShotRenditionParameters;
import com.example.platform.operation.operation.OperationRequest;
import com.example.platform.operation.operation.OperationTargetRequest.ClipSelectionTargetRequest;
import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.semantics.selection.SelectionSpec;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ShotReplacementReceiptTest {
    @Test
    void aDifferentShotVersionMustBePinnedAndCannotBorrowADelivery() {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        java.util.function.Function<String, String> digest = version ->
                com.example.platform.operation.operation.ParameterDigest.compute(def.definitionId(), def.version(),
                        new ReplaceShotRenditionParameters("1".repeat(64), "a", "2".repeat(64), "s0",
                                "b", "3".repeat(64), "s1", null, null, version));
        org.junit.jupiter.api.Assertions.assertNotEquals(digest.apply("4".repeat(64)), digest.apply(null));
        org.junit.jupiter.api.Assertions.assertNotEquals(digest.apply("4".repeat(64)), digest.apply("5".repeat(64)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> digest.apply("1".repeat(64)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new ReplaceShotRenditionParameters("1".repeat(64), "a", "2".repeat(64), "s0", "b",
                        "3".repeat(64), "s1", "a65b366c-de4d-409d-bfad-4d42423918b0", null, "4".repeat(64)));
    }

    @Test
    void deliveryIdentityIsPartOfTheReviewedOperation() {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        var manual = new ReplaceShotRenditionParameters("1".repeat(64), "a", "2".repeat(64), "s0",
                "b", "3".repeat(64), "s1");
        var delivered = new ReplaceShotRenditionParameters(manual.shotVersion(), manual.fromArtifactId(),
                manual.fromContentDigest(), manual.fromStreamId(), manual.artifactId(), manual.contentDigest(),
                manual.mediaStreamId(), "a65b366c-de4d-409d-bfad-4d42423918b0");
        org.junit.jupiter.api.Assertions.assertNotEquals(
                com.example.platform.operation.operation.ParameterDigest.compute(def.definitionId(), def.version(), manual),
                com.example.platform.operation.operation.ParameterDigest.compute(def.definitionId(), def.version(), delivered));
    }

    @Test
    void intervalOriginIsPinnedByTheReviewedDigest() {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        java.util.function.Function<String, String> digest = origin ->
                com.example.platform.operation.operation.ParameterDigest.compute(def.definitionId(), def.version(),
                        new ReplaceShotRenditionParameters("1".repeat(64), "source", "2".repeat(64), "s0",
                                "enhanced", "3".repeat(64), "s1", "a65b366c-de4d-409d-bfad-4d42423918b0", origin));
        assertEquals(digest.apply("3/8"), digest.apply("6/16"));
        org.junit.jupiter.api.Assertions.assertNotEquals(digest.apply("3/8"), digest.apply("1/4"));
        org.junit.jupiter.api.Assertions.assertNotEquals(digest.apply("0"), digest.apply(null));
    }

    @Test
    void acceptedChangeSurvivesTheRevisionProvenanceRoundTrip() {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        var pins = new ReplaceShotRenditionParameters("1".repeat(64), "clay", "2".repeat(64), "s0",
                "final", "3".repeat(64), "s1", "a65b366c-de4d-409d-bfad-4d42423918b0", "3/8");
        var target = new ClipSelectionTargetRequest("project",
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("second"))), SelectionSpec.ExpansionPolicy.EXACT);
        var request = new OperationRequest(def.definitionId(), def.version(), target, pins, "base", "hash", null);
        var descriptor = new BatchStepDescriptor(0, def.definitionId().value(), "1.0", "params", "second", "step", "result", List.of(), null);
        var plan = new OperationBatchPlan<>(OperationBatchPlan.FORMAT_VERSION, "batch",
                new VersionedAggregateRef("TIMELINE","tenant","project","project","main"), "base", "hash",
                List.of(descriptor), "candidate", "result", "digest", false, List.of());
        var recorded = BatchCommitProvenance.of(plan, "Picture replacement", List.of(request));
        var receipt = BatchCommitProvenance.proposalTrace(recorded.changeSummaryJson()).orElseThrow();
        assertEquals(new BatchCommitProvenance.RenditionChange("second", pins), receipt.steps().getFirst().renditionChange());
    }
}
