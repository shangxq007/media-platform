package com.example.platform.operation.application;

import static com.example.platform.timeline.semantics.effect.VideoTransform.UNIT;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.BasicVideoEffect;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.effect.ClipAudioFades;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A stateless, versioned authoring recipe. Only ordinary Timeline operations are committed. */
@Service
public final class PortraitCompositionRecipe {
    public static final String RECIPE = "portrait-blurred-background.v1";
    private static final CompositionAspectRatio PORTRAIT = new CompositionAspectRatio(9, 16);
    private final TimelineSourcePreflight sourcePreflight;
    private final ArtifactSourceFactsQuery facts;
    private final TimelineBatchCommandMapper mapper;
    private final CanonicalBatchInvocationService batches;

    public PortraitCompositionRecipe(TimelineSourcePreflight sourcePreflight, ArtifactSourceFactsQuery facts,
            TimelineBatchCommandMapper mapper, CanonicalBatchInvocationService batches) {
        this.sourcePreflight = sourcePreflight;
        this.facts = facts;
        this.mapper = mapper;
        this.batches = batches;
    }

    public record Request(String recipe, String baseContentHash, String batchId, String clipId,
            Integer blurRadiusPixels, Integer foregroundOffsetXMicros, Integer foregroundOffsetYMicros,
            Integer foregroundScaleMicros) {}

    public record Plan(String recipe, TimelineBatchCommand batch, String batchDigest, String candidateContentHash,
            TimelineDocument candidate, String backgroundClipId, String foregroundClipId) {}

    public Plan preview(String tenant, String project, String revision, CanonicalActor actor, Request request) {
        if (request == null || !RECIPE.equals(request.recipe()) || request.batchId() == null
                || !request.batchId().matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || request.clipId() == null || request.clipId().isBlank()) {
            throw new IllegalArgumentException("A versioned portrait request, batch UUID and selected clip are required");
        }
        int blur = BasicVideoEffect.requireBlurRadius(request.blurRadiusPixels());
        int x = inRange(request.foregroundOffsetXMicros(), -UNIT, UNIT, "Foreground X offset");
        int y = inRange(request.foregroundOffsetYMicros(), -UNIT, UNIT, "Foreground Y offset");
        int scale = inRange(request.foregroundScaleMicros(), UNIT / 4, UNIT * 2, "Foreground scale");
        var baseline = sourcePreflight.resolve(tenant, project, revision, request.baseContentHash());
        if (!PORTRAIT.equals(baseline.getMetadata().effectiveCompositionAspectRatio())) {
            throw new IllegalArgumentException("Set the Timeline canvas to 9:16 before previewing this recipe");
        }
        var video = baseline.getTracks().stream().filter(track -> track.type() == TrackType.VIDEO)
                .flatMap(track -> track.clips().stream()).toList();
        TimelineClip clip = video.stream().filter(item -> request.clipId().equals(item.getClipId().value()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("The selected video is not on the pinned Timeline"));
        if (!"MEDIA_STREAM".equals(clip.getSourceKind())
                || !ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping())
                || clip.getTrimStart() == null || clip.getTrimEnd() == null || clip.getArtifactId() == null
                || clip.getContentDigest() == null || clip.getMediaAssetId() == null || clip.getMediaStreamId() == null
                || !clip.getTrimEnd().subtract(clip.getTrimStart()).equals(clip.getEndTime().subtract(clip.getStartTime()))) {
            throw new IllegalArgumentException("Select a pinned video clip at 1× forward speed");
        }
        if (!VideoTransform.IDENTITY.equals(clip.getTransform()) || clip.getEffects().stream()
                .anyMatch(effect -> !ClipAudioFades.FADE_IN.equals(effect.effectKey())
                        && !ClipAudioFades.FADE_OUT.equals(effect.effectKey()))
                || baseline.getAutomations().stream().anyMatch(curve -> curve.targetEntityId().equals(request.clipId())
                        && !curve.parameterPath().startsWith("audio."))
                || baseline.getTransitions().stream().anyMatch(t -> "VIDEO".equalsIgnoreCase(t.mediaType())
                        && (t.incomingClipId().equals(request.clipId()) || t.outgoingClipId().equals(request.clipId())))
                || video.stream().anyMatch(other -> other != clip && other.getStartTime().compareTo(clip.getEndTime()) < 0
                        && clip.getStartTime().compareTo(other.getEndTime()) < 0)) {
            throw new IllegalArgumentException("Select an untransformed picture with no effects, picture transition or overlapping picture");
        }
        var source = facts.find(tenant, project, new ArtifactId(clip.getArtifactId()), ContentDigest.sha256(clip.getContentDigest()))
                .stream().flatMap(item -> item.streams().stream())
                .filter(item -> item.kind() == ArtifactSourceFacts.Kind.VIDEO && !item.stillImage()
                        && item.streamId().equals(clip.getMediaStreamId()) && item.displayAspectRatio() != null)
                .findFirst().map(item -> CompositionAspectRatio.fromKey(item.displayAspectRatio()))
                .filter(aspect -> aspect.numerator() > aspect.denominator())
                .orElseThrow(() -> new IllegalArgumentException("Select landscape motion footage with a verified display aspect"));
        var geometry = geometry(source, x, y, scale);
        String foregroundTrack = "portrait-track-" + request.batchId();
        String foreground = "portrait-clip-" + request.batchId();
        String background = request.clipId();
        List<TimelineOperationStep> steps = List.of(
                step("timeline.track.add", "1.0", null, Map.of("trackId", foregroundTrack, "trackType", "VIDEO")),
                step("timeline.media-clip.add", "1.0", null, Map.ofEntries(
                        Map.entry("trackId", foregroundTrack), Map.entry("clipId", foreground),
                        Map.entry("mediaAssetId", clip.getMediaAssetId()), Map.entry("mediaStreamId", clip.getMediaStreamId()),
                        Map.entry("artifactId", clip.getArtifactId()), Map.entry("contentDigest", clip.getContentDigest()),
                        Map.entry("sourceStart", clip.getTrimStart().toString()), Map.entry("sourceEnd", clip.getTrimEnd().toString()),
                        Map.entry("timelineStart", clip.getStartTime().toString()), Map.entry("timelineEnd", clip.getEndTime().toString()),
                        Map.entry("rateNumerator", 1), Map.entry("rateDenominator", 1), Map.entry("direction", "FORWARD"))),
                step("timeline.clip.transform.set", "2.0", background, parameters(geometry.background())),
                step("timeline.clip.effect.set", "2.0", background, Map.of("brightness", 0, "contrast", 1,
                        "saturation", 1, "grayscale", false, "fadeInSeconds", 0, "fadeOutSeconds", 0,
                        "enabled", true, "blurRadiusPixels", blur)),
                step("timeline.clip.transform.set", "2.0", foreground, parameters(geometry.foreground())));
        var command = new TimelineBatchCommand(request.batchId(), revision, request.baseContentHash(),
                "Portrait composition", steps);
        var result = batches.previewTimelineCandidate(mapper.toBatchRequest(tenant, project, command),
                OperationBatchContext.preview(actor, null));
        return new Plan(RECIPE, command, result.batchDigest(), result.finalCandidateHash(),
                result.document(), background, foreground);
    }

    record Geometry(VideoTransform background, VideoTransform foreground) {}

    static Geometry geometry(CompositionAspectRatio source, int x, int y, int scale) {
        // Rounding the two displayed dimensions independently keeps each error below one micro-unit.
        long numerator = 9L * source.denominator();
        long denominator = 16L * source.numerator();
        int crop = Math.max(1, rounded(UNIT * numerator, denominator));
        int left = (UNIT - crop) / 2;
        int height = Math.max(1, rounded(scale * numerator, denominator));
        return new Geometry(new VideoTransform(0, 0, UNIT, UNIT, 0, left, left + crop, 0, UNIT, UNIT),
                new VideoTransform((UNIT - scale) / 2 + x, (UNIT - height) / 2 + y, scale, height,
                        0, 0, UNIT, 0, UNIT, UNIT));
    }

    private static int rounded(long numerator, long denominator) {
        return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP).intValueExact();
    }

    private static int inRange(Integer value, int min, int max, String description) {
        if (value == null || value < min || value > max) {
            throw new IllegalArgumentException(description + " must be an integer from " + min + " to " + max);
        }
        return value;
    }

    private static TimelineOperationStep step(String id, String version, String clip, Map<String, Object> parameters) {
        return new TimelineOperationStep(id, version,
                clip == null ? null : new TimelineBatchCommand.Target(clip, null, null, null, null), parameters, null);
    }

    private static Map<String, Object> parameters(VideoTransform transform) {
        return Map.ofEntries(Map.entry("format", transform.format()),
                Map.entry("positionXMicros", transform.positionXMicros()), Map.entry("positionYMicros", transform.positionYMicros()),
                Map.entry("scaleXMicros", transform.scaleXMicros()), Map.entry("scaleYMicros", transform.scaleYMicros()),
                Map.entry("rotationMicroDegrees", transform.rotationMicroDegrees()), Map.entry("cropLeftMicros", transform.cropLeftMicros()),
                Map.entry("cropRightMicros", transform.cropRightMicros()), Map.entry("cropTopMicros", transform.cropTopMicros()),
                Map.entry("cropBottomMicros", transform.cropBottomMicros()), Map.entry("opacityMicros", transform.opacityMicros()));
    }
}
