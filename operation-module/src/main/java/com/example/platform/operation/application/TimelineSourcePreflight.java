package com.example.platform.operation.application;

import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.operation.batch.VersionedAggregateRef;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;

/** Read-only source coverage on the pinned timeline revision. */
@Service
public final class TimelineSourcePreflight {
    public enum MediaRequirement { PICTURE_ONLY, PICTURE_AND_EMBEDDED_AUDIO }

    private final TimelineBatchTargetDomain timelines;
    private final TimelineVideoSourceInspection sources;

    public TimelineSourcePreflight(TimelineBatchTargetDomain timelines, ObjectProvider<TimelineVideoSourceInspection> sources) {
        this.timelines = timelines;
        this.sources = sources.getIfAvailable();
    }

    public record PreflightRequest(String baseContentHash, String trackId, String clipId, MediaRequirement requirement,
                                   String sourceIn, String sourceOut) {}
    public record Range(String sourceIn, String sourceOut) {
        static Range of(MediaTime in, MediaTime out) { return new Range(in.toString(), out.toString()); }
    }
    public record SourceIssue(String streamKind, String reason, Range missing) {}
    public record Preflight(String projectId, String baseRevisionId, String baseContentHash, String trackId, String clipId,
                            MediaRequirement requirement, Range savedRange, Range requestedRange, String videoStreamId, String audioStreamId,
                            boolean eligible, SourceIssue issue, List<Range> usableIntervals) {}

    public Preflight preflight(String tenant, String project, String revision, PreflightRequest request) {
        if (request == null || request.requirement() == null) {
            throw new IllegalArgumentException("A media requirement is required.");
        }
        var timeline = resolve(tenant, project, revision, request.baseContentHash());
        var track = timeline.getTracks().stream().filter(t -> t.trackId().equals(request.trackId()) && t.type() == TrackType.VIDEO)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Video track is not in the pinned revision."));
        var clip = track.clips().stream().filter(c -> c.getClipId().value().equals(request.clipId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Video clip is not on the selected track."));
        var in = parseSourceTime(request.sourceIn());
        var out = parseSourceTime(request.sourceOut());
        if (out.compareTo(in) <= 0) throw new IllegalArgumentException("Source out must be after source in.");
        var use = assessCoverage(tenant, project, clip, request.requirement(), in, out, false);
        var issue = use.issue() == null ? null : new SourceIssue(use.issue().streamKind(), use.issue().reason(),
                use.issue().missing() == null ? null : Range.of(use.issue().missing().in(), use.issue().missing().out()));
        var saved = clip.getTrimStart() == null || clip.getTrimEnd() == null ? null : Range.of(clip.getTrimStart(), clip.getTrimEnd());
        return new Preflight(project, revision, request.baseContentHash(), track.trackId(), clip.getClipId().value(), request.requirement(),
                saved, Range.of(in, out), use.videoStreamId(), use.audioStreamId(), issue == null, issue,
                use.usable().stream().map(window -> Range.of(window.in(), window.out())).toList());
    }

    TimelineDocument resolve(String tenant, String project, String revision, String hash) {
        if (hash == null || !hash.matches(TimelineBatchCommand.TIMELINE_DIGEST)) {
            throw new IllegalArgumentException("An exact saved revision content hash is required");
        }
        return timelines.resolveBase(new VersionedAggregateRef("TIMELINE", tenant, project, project, "main"), revision, hash);
    }

    private static MediaTime parseSourceTime(String value) {
        if (value == null || !value.matches("[0-9]{1,19}(/[1-9][0-9]{0,18})?")) {
            throw new IllegalArgumentException("Use a nonnegative exact source time, for example 6 or 4504/375.");
        }
        return MediaTime.parse(value.contains("/") ? value : value + "/1");
    }

    TimelineVideoSourceInspection.VideoUse assess(String tenant, String project, TimelineClip clip, MediaRequirement requirement,
                                                      MediaTime in, MediaTime out) {
        return assessCoverage(tenant, project, clip, requirement, in, out, true);
    }

    private TimelineVideoSourceInspection.VideoUse assessCoverage(String tenant, String project, TimelineClip clip,
            MediaRequirement requirement, MediaTime in, MediaTime out, boolean editorial) {
        if (clip.getTemporalMapping() instanceof com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping
                && requirement == MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO) {
            return new TimelineVideoSourceInspection.VideoUse(clip.getMediaStreamId(), null, List.of(),
                    new TimelineVideoSourceInspection.SourceIssue("AUDIO", "A held picture does not play embedded audio.", null));
        }
        if (!"MEDIA_STREAM".equals(clip.getSourceKind()) || editorial && !ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping())
                || clip.getTrimStart() == null || clip.getTrimEnd() == null || clip.getMediaAssetId() == null
                || clip.getMediaStreamId() == null || clip.getArtifactId() == null || clip.getContentDigest() == null
                || editorial && !clip.getTrimEnd().subtract(clip.getTrimStart()).equals(clip.getEndTime().subtract(clip.getStartTime()))) {
            return new TimelineVideoSourceInspection.VideoUse(clip.getMediaStreamId(), null, List.of(),
                    new TimelineVideoSourceInspection.SourceIssue("SOURCE", editorial ? "Source inspection requires a pinned video source at 1× forward speed." : "Source inspection requires a pinned video source.", null));
        }
        var binding = new MediaStreamSourceBinding(MediaAssetId.of(clip.getMediaAssetId()),
                MediaStreamId.of(clip.getMediaStreamId()), new ArtifactId(clip.getArtifactId()),
                ContentDigest.sha256(clip.getContentDigest()), new MediaClip.TimeRange(in, out));
        return sources == null ? new TimelineVideoSourceInspection.VideoUse(clip.getMediaStreamId(), null, List.of(),
                new TimelineVideoSourceInspection.SourceIssue("SOURCE", "Source eligibility inspection is unavailable.", null))
                : sources.inspectVideoUse(binding, tenant, project, requirement == MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO);
    }
}
