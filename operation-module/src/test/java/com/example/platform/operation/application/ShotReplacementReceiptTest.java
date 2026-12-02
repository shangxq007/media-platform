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
    void acceptedChangeSurvivesTheRevisionProvenanceRoundTrip() {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        var pins = new ReplaceShotRenditionParameters("1".repeat(64), "clay", "2".repeat(64), "s0",
                "final", "3".repeat(64), "s1");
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
