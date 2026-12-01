package com.example.platform.operation.application;

import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import static com.example.platform.operation.application.TimelineSourcePreflight.MediaRequirement.*;
import static org.junit.jupiter.api.Assertions.*;

class TimelineSourcePreflightTest {
    @Test void onePinnedPictureCanBeUsedWithoutSoundOrRejectedWhenItsSourceSoundIsRequired() {
        var in = MediaTime.parse("6/1");
        var out = MediaTime.parse("27/1");
        var coverage = new ArtifactSourceFacts.PlaybackInterval(MediaTime.ZERO, out);
        var picture = new ArtifactSourceFacts.Stream("v", ArtifactSourceFacts.Kind.VIDEO, out, null, false,
                coverage, new ArtifactSourceFacts.DecodedCoverage(List.of(coverage)));
        var facts = new ArtifactSourceFacts(out, List.of(picture), new ArtifactSourceFacts.StreamCounts(1, 0));
        TimelineVideoSourceInspection inspection = (binding, tenant, project, withAudio) -> {
            assertEquals(in, binding.sourceRange().start());
            assertEquals(out, binding.sourceRange().end());
            var issue = facts.videoIssue(binding.mediaStreamId().value(), in, out, withAudio)
                    .map(i -> new TimelineVideoSourceInspection.SourceIssue(i.streamKind().name(), i.message(), null));
            return new TimelineVideoSourceInspection.VideoUse("v", null, List.of(), issue.orElse(null));
        };
        var beans = new StaticListableBeanFactory(Map.of("inspection", inspection));
        var service = new TimelineSourcePreflight(null, beans.getBeanProvider(TimelineVideoSourceInspection.class));
        var clip = new TimelineClip("clip", "asset", "v", "artifact", "a".repeat(64), MediaTime.ZERO,
                out.subtract(in), in, out, "MEDIA_STREAM", ConstantRateTemporalMapping.identity(), List.of(), VideoTransform.IDENTITY);
        assertNull(service.assess("tenant", "project", clip, PICTURE_ONLY, in, out).issue());
        var required = service.assess("tenant", "project", clip, PICTURE_AND_EMBEDDED_AUDIO, in, out);
        assertEquals("AUDIO", required.issue().streamKind());
        assertNull(service.assess("tenant", "project", clip, PICTURE_ONLY, in, out).issue());
    }
}
