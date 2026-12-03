package com.example.platform.operation.application;

import com.example.platform.audio.domain.mix.AudioRoute;
import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.semantics.relationship.AlignmentRelationship;
import com.example.platform.timeline.semantics.relationship.GroupRelationship;
import com.example.platform.timeline.semantics.relationship.SyncRelationship;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A pinned edit proposal composed entirely of ordinary Batch v2 operations. */
@Service
public final class TemporalHoldPlan {
    private final TimelineSourcePreflight preflight;
    private final TimelineBatchCommandMapper mapper;
    private final CanonicalBatchInvocationService batches;

    public TemporalHoldPlan(TimelineSourcePreflight preflight, TimelineBatchCommandMapper mapper,
                            CanonicalBatchInvocationService batches) {
        this.preflight = preflight;
        this.mapper = mapper;
        this.batches = batches;
    }

    public record Request(String baseContentHash, String batchId, String trackId, String clipId, String at, String duration) {}
    public record Proposal(TimelineBatchCommand batch, String batchDigest, String candidateContentHash,
                           com.example.platform.timeline.canonical.TimelineDocument document,
                           String sourcePosition, String holdClipId, String resumeClipId) {}

    public Proposal preview(String tenant, String project, String revision, CanonicalActor actor, Request request,
                            MediaTime selectedPresentation) {
        var duration = MediaTime.parse(request.duration());
        if (duration.ticks() <= 0 || duration.isGreaterThan(MediaTime.parse("60/1"))
                || request.batchId() == null || !request.batchId().matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Choose an exact positive hold of up to 60 seconds and a batch UUID");
        }
        var base = preflight.resolve(tenant, project, revision, request.baseContentHash());
        var track = base.getTracks().stream().filter(t -> t.trackId().equals(request.trackId())
                && t.type() == TrackType.VIDEO).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Select a pinned video placement"));
        var clip = track.clips().stream().filter(c -> c.getClipId().value().equals(request.clipId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Select a pinned video placement"));
        var downstream = track.clips().stream().filter(c -> !c.getStartTime().isLessThan(clip.getEndTime())).toList();
        var moving = downstream.stream().map(c -> c.getClipId().value()).collect(java.util.stream.Collectors.toSet());
        moving.add(request.clipId());
        if (!clip.getEffects().isEmpty() || base.getAutomations().stream().anyMatch(a -> a.targetEntityId().equals(request.clipId()))
                || base.getTransitions().stream().anyMatch(t -> moving.contains(t.incomingClipId()) || moving.contains(t.outgoingClipId()))
                || base.getSemanticRelationships().stream().anyMatch(relationship -> switch (relationship) {
                    case GroupRelationship group -> group.members().stream().anyMatch(id -> moving.contains(id.value()));
                    case SyncRelationship sync -> moving.contains(sync.endpointA().value()) || moving.contains(sync.endpointB().value());
                    case AlignmentRelationship alignment -> java.util.stream.Stream
                            .concat(alignment.sourceUnits().stream(), alignment.derivedUnits().stream())
                            .anyMatch(id -> moving.contains(id.value()));
                })) {
            throw new IllegalArgumentException("Detach the affected transition, relationship or clip-local animation before inserting a hold");
        }
        var steps = new ArrayList<TimelineOperationStep>();
        var sourcePosition = selectedPresentation;
        String holdId = "hold-" + request.batchId(), resumeId = "resume-" + request.batchId();
        if (clip.getTemporalMapping() instanceof FreezeTemporalMapping held) {
            holdId = clip.getClipId().value();
            resumeId = null;
            sourcePosition = held.sourcePosition();
            var newEnd = clip.getStartTime().add(duration);
            var comparison = newEnd.compareTo(clip.getEndTime());
            if (comparison == 0) throw new IllegalArgumentException("Change the saved hold duration before Preview");
            if (comparison > 0) move(steps, downstream, newEnd.subtract(clip.getEndTime()), true);
            steps.add(step("timeline.delete", holdId, Map.of()));
            if (comparison < 0) move(steps, downstream, clip.getEndTime().subtract(newEnd), false);
            hold(steps, track.trackId(), clip, holdId, clip.getStartTime(), newEnd, sourcePosition);
        } else if (clip.getTemporalMapping() instanceof ConstantRateTemporalMapping rate) {
            var at = MediaTime.parse(request.at());
            if (!at.isGreaterThan(clip.getStartTime()) || !at.isLessThan(clip.getEndTime())
                    || sourcePosition == null || sourcePosition.isLessThan(clip.getTrimStart())
                    || !sourcePosition.isLessThan(clip.getTrimEnd())) {
                throw new IllegalArgumentException("Choose a decoded presentation strictly inside the selected placement");
            }
            var reverse = rate.direction() == PlaybackDirection.REVERSE;
            var boundary = com.example.platform.timeline.semantics.clip.TimelineSourcePlayback.cursor(track.trackId(), clip, at);
            if (sourcePosition.isGreaterThan(boundary) || reverse && sourcePosition.isEqualTo(boundary)) {
                throw new IllegalArgumentException("The reviewed picture is not eligible at the exact source cursor");
            }
            var route = base.getAudioMix().routes().stream()
                    .filter(r -> r.input().trackId().equals(track.trackId()) && r.input().clipId().equals(request.clipId()))
                    .findFirst().orElse(null);
            if (route != null && !route.dspChain().isEmpty()) {
                throw new IllegalArgumentException("Remove the selected clip's audio processing chain before inserting a hold");
            }
            move(steps, downstream, duration, true);
            steps.add(step("timeline.trim", request.clipId(), Map.of("edge", "END", "delta", clip.getEndTime().subtract(at).toString())));
            hold(steps, track.trackId(), clip, holdId, at, at.add(duration), sourcePosition);
            add(steps, track.trackId(), clip, resumeId, at.add(duration), clip.getEndTime().add(duration),
                    reverse ? clip.getTrimStart() : boundary, reverse ? boundary : clip.getTrimEnd(), rate);
            if (route != null) copyAudio(steps, track.trackId(), resumeId, route);
        } else {
            throw new IllegalArgumentException("This temporal mapping cannot be held");
        }
        var batch = new TimelineBatchCommand(request.batchId(), revision, request.baseContentHash(), "Freeze frame", List.copyOf(steps));
        var planned = batches.previewTimelineCandidate(mapper.toBatchRequest(tenant, project, batch), OperationBatchContext.preview(actor, null));
        return new Proposal(batch, planned.batchDigest(), planned.finalCandidateHash(), planned.document(),
                sourcePosition.toString(), holdId, resumeId);
    }

    private static void move(List<TimelineOperationStep> steps, List<TimelineClip> downstream, MediaTime delta, boolean later) {
        var byStart = Comparator.comparing(TimelineClip::getStartTime);
        for (var clip : downstream.stream().sorted(later ? byStart.reversed() : byStart).toList()) {
            var start = later ? clip.getStartTime().add(delta) : clip.getStartTime().subtract(delta);
            steps.add(step("timeline.move", clip.getClipId().value(), Map.of("delta", start.toString(), "absolute", true)));
        }
    }

    private static void hold(List<TimelineOperationStep> steps, String track, TimelineClip source, String id,
                             MediaTime start, MediaTime end, MediaTime frame) {
        var size = source.getTrimEnd().subtract(source.getTrimStart());
        var playback = end.subtract(start);
        var ratio = size.multiplyRational(playback.timeScale(), playback.ticks());
        add(steps, track, source, id, start, end, source.getTrimStart(), source.getTrimEnd(),
                ConstantRateTemporalMapping.of(ratio.ticks(), ratio.timeScale(), PlaybackDirection.FORWARD));
        steps.add(step("timeline.temporal.freeze", id, Map.of("sourcePosition", frame.toString())));
    }

    private static void add(List<TimelineOperationStep> steps, String track, TimelineClip source, String id,
                            MediaTime start, MediaTime end, MediaTime in, MediaTime out, ConstantRateTemporalMapping rate) {
        steps.add(step("timeline.media-clip.add", null, Map.ofEntries(
                Map.entry("trackId", track), Map.entry("clipId", id), Map.entry("mediaAssetId", source.getMediaAssetId()),
                Map.entry("mediaStreamId", source.getMediaStreamId()), Map.entry("artifactId", source.getArtifactId()),
                Map.entry("contentDigest", source.getContentDigest()), Map.entry("sourceStart", in.toString()),
                Map.entry("sourceEnd", out.toString()), Map.entry("timelineStart", start.toString()),
                Map.entry("timelineEnd", end.toString()), Map.entry("rateNumerator", rate.rate().numerator()),
                Map.entry("rateDenominator", rate.rate().denominator()), Map.entry("direction", rate.direction().name()))));
        var transform = source.getTransform();
        if (!VideoTransform.IDENTITY.equals(transform)) {
            steps.add(new TimelineOperationStep("timeline.clip.transform.set", "2.0",
                    new TimelineBatchCommand.Target(id, null, null, null, null),
                    TimelineTransformFields.encode(transform), null));
        }
    }

    private static void copyAudio(List<TimelineOperationStep> steps, String track, String clipId, AudioRoute route) {
        var target = new TimelineBatchCommand.Target(clipId, null, null, null, track);
        steps.add(new TimelineOperationStep("audio.mute.set", "1.0", target, Map.of("muted", route.mute().muted()), null));
        if (route.gain().linear() != 1) steps.add(new TimelineOperationStep("audio.gain.set", "1.0", target,
                Map.of("linear", route.gain().linear()), null));
        if (route.balance().value() != 0) steps.add(new TimelineOperationStep("audio.balance.set", "1.0", target,
                Map.of("value", route.balance().value()), null));
    }

    private static TimelineOperationStep step(String id, String clip, Map<String, Object> parameters) {
        return new TimelineOperationStep(id, "1.0", clip == null ? null
                : new TimelineBatchCommand.Target(clip, null, null, null, null), parameters, null);
    }
}
