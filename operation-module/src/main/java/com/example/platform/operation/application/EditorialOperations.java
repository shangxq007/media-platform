package com.example.platform.operation.application;

import com.example.platform.operation.application.EditorialTemplatePlanner.Shot;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineTrack;
import java.util.Map;

import static java.util.Map.entry;

/** The editorial recipes emit the existing versioned Batch v2 operations. */
final class EditorialOperations {
    private EditorialOperations() {}

    static TimelineOperationStep step(String id, TimelineBatchCommand.Target target, Map<String,Object> parameters) {
        return new TimelineOperationStep(id, "1.0", target, parameters, null);
    }
    static TimelineOperationStep deleteReel(TimelineTrack track) {
        return step("timeline.delete", new TimelineBatchCommand.Target(null,
                track.clips().stream().map(c -> c.getClipId().value()).toList(), null, null, null), Map.of());
    }
    static TimelineOperationStep routeSourceAudio(Shot shot) {
        return step("audio.gain.set", new TimelineBatchCommand.Target(shot.clipId(), null, null, null, shot.trackId()),
                Map.of("linear", 1));
    }
    static TimelineOperationStep add(Shot shot, TimelineClip source) {
        return step("timeline.media-clip.add", null, Map.ofEntries(
                entry("clipId", shot.clipId()), entry("trackId", shot.trackId()), entry("mediaAssetId", source.getMediaAssetId()),
                entry("artifactId", source.getArtifactId()), entry("contentDigest", source.getContentDigest()),
                entry("mediaStreamId", source.getMediaStreamId()), entry("rateNumerator", 1), entry("rateDenominator", 1),
                entry("direction", "FORWARD"), entry("sourceStart", shot.sourceIn()), entry("sourceEnd", shot.sourceOut()),
                entry("timelineStart", shot.timelineIn()), entry("timelineEnd", shot.timelineOut())));
    }
}
