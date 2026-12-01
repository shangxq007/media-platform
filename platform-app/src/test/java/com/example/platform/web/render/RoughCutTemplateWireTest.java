package com.example.platform.web.render;

import com.example.platform.operation.application.RoughCutTemplatePlanner.ProposedStep;
import com.example.platform.operation.application.RoughCutTemplatePlanner.Target;
import com.example.platform.operation.application.TimelineBatchCommandMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class RoughCutTemplateWireTest {
    @Test void templateProposalSerializesDirectlyIntoStrictPreviewInput() {
        var steps = List.of(
                new ProposedStep("timeline.delete", "1.0", new Target(null, List.of("clip"), null), Map.of()),
                new ProposedStep("timeline.media-clip.add", "1.0", null,
                        Map.ofEntries(entry("clipId", "clip"), entry("trackId", "video"), entry("mediaAssetId", "asset"),
                                entry("artifactId", "artifact"), entry("mediaStreamId", "stream"), entry("contentDigest", "a".repeat(64)),
                                entry("timelineStart", "0"), entry("timelineEnd", "1/1"),
                                entry("sourceStart", "0"), entry("sourceEnd", "1/1"),
                                entry("rateNumerator", 1), entry("rateDenominator", 1), entry("direction", "FORWARD"))),
                new ProposedStep("audio.gain.set", "1.0", new Target("clip", null, "video"), Map.of("linear", 1)));
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        String body = mapper.writeValueAsString(Map.of("batchId", "template", "baseRevisionId", "r1",
                "baseContentHash", "A".repeat(43) + "=", "operations", steps));
        assertFalse(body.contains(":null"));
        var batch = new TimelineBatchCommandMapper().toBatchRequest("tenant", "project",
                TimelineBatchOperationController.decode(body));
        assertEquals(steps.size(), batch.operations().size());
    }
}
