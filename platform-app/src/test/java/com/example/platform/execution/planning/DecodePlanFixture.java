package com.example.platform.execution.planning;

import com.example.platform.execution.domain.*;
import com.example.platform.execution.planning.ExecutionIoProjection.OutputDeclaration;
import com.example.platform.execution.planning.PhysicalExecutionPlan.PhysicalPlanUnit;
import com.example.platform.render.domain.renderplan.*;
import com.example.platform.render.domain.renderplan.RenderArtifactReference.FinalArtifactExpectation;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import java.util.List;

/** V1 decode fixtures. Timed plans use the same two-second, 30 fps extent as the PostgreSQL cases. */
public final class DecodePlanFixture {
    private DecodePlanFixture() {}

    private static final MediaTime ZERO = MediaTime.ofRational(0, 1);
    private static final MediaTime TWO = MediaTime.ofRational(2, 1);
    private static final FrameRate FPS = FrameRate.of(30, 1);

    public static PhysicalExecutionPlan untimed(String suffix, String output, String id, String fingerprint, String digest) {
        return plan(id, fingerprint, digest, List.of(decode(suffix, output, false, false)), null);
    }

    public static PhysicalExecutionPlan timed(String suffix, String id, String fingerprint, String digest, boolean master) {
        return plan(id, fingerprint, digest,
                List.of(decode(suffix, "1", true, master)), new RenderExtent(ZERO, TWO, FPS));
    }

    public static PhysicalExecutionPlan twoTasks() {
        return plan("plan-2task", "fingerprint-2task", "digest-2task",
                List.of(decode("a2", "a2", false, false), decode("b2", "b2", false, false)), null);
    }

    private static PhysicalExecutionPlan plan(String id, String fingerprint, String digest,
                                               List<PhysicalPlanUnit> units, RenderExtent extent) {
        return new PhysicalExecutionPlan("1", new ExecutionPlanId(id), ExecutionPlanSchemaVersion.V1,
                new RenderPlanFingerprint(fingerprint), units, extent, new PhysicalExecutionPlanDigest(digest));
    }

    private static PhysicalPlanUnit decode(String suffix, String output, boolean timed, boolean master) {
        var logical = "logical-unit-" + suffix;
        var node = new RenderNodeId("render-unit-" + suffix);
        var declaration = new OutputDeclaration(new ExecutionOutputId("output-" + output), logical, node,
                List.of(), List.of(), List.of(),
                master ? List.of(new FinalArtifactExpectation(RenderOutputRole.RENDER_MASTER)) : List.of());
        return new PhysicalPlanUnit(new ExecutionStepId("unit-" + suffix), logical, node,
                new RenderNodeKind.Decode(), "decode", List.of(), List.of(declaration), List.of(),
                timed ? new RenderSampleWindow(ZERO, TWO, FPS) : null,
                timed ? new RenderExecutionCoverage(ZERO, TWO, FPS) : null, List.of(), List.of(),
                timed ? new RenderExtent(ZERO, TWO, FPS) : null, true);
    }
}
