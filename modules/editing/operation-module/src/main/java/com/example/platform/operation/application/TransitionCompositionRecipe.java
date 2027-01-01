package com.example.platform.operation.application;

import static com.example.platform.timeline.semantics.effect.VideoTransform.UNIT;

import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.PositionKeys;
import com.example.platform.timeline.semantics.effect.ScaleKeys;
import com.example.platform.timeline.semantics.effect.SourceEdgeMask;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Read-only expansion of reviewed preset data into the existing canonical editing operations. */
@Service
public final class TransitionCompositionRecipe {
    private static final String SCHEMA = "source-feather-dissolve.v1";
    private final TimelineSourcePreflight sourcePreflight;
    private final TimelineBatchCommandMapper mapper;
    private final CanonicalBatchInvocationService batches;
    private final List<Preset> presets;

    public TransitionCompositionRecipe(TimelineSourcePreflight sourcePreflight,
            TimelineBatchCommandMapper mapper, CanonicalBatchInvocationService batches) {
        this.sourcePreflight = sourcePreflight;
        this.mapper = mapper;
        this.batches = batches;
        this.presets = loadCatalog();
    }

    public record Request(String presetId, String baseContentHash, String batchId, String outgoingClipId,
            String incomingClipId, Settings settings) {}

    public record Settings(String duration, Integer featherWidthMicros, Integer endScaleMicros,
            Integer endOffsetXMicros, Integer endOffsetYMicros) {
        private Settings withDefaults(Settings defaults) {
            return new Settings(duration == null ? defaults.duration : duration,
                    featherWidthMicros == null ? defaults.featherWidthMicros : featherWidthMicros,
                    endScaleMicros == null ? defaults.endScaleMicros : endScaleMicros,
                    endOffsetXMicros == null ? defaults.endOffsetXMicros : endOffsetXMicros,
                    endOffsetYMicros == null ? defaults.endOffsetYMicros : endOffsetYMicros);
        }
    }

    public record Preset(String id, String label, Settings defaults) {}
    record Catalog(String schema, List<Preset> presets) {}

    public record Plan(String presetId, TimelineBatchCommand batch, String batchDigest, String candidateContentHash,
            TimelineDocument candidate, Settings settings) {}

    public List<Preset> presets() { return presets; }

    public Plan preview(String tenant, String project, String revision, CanonicalActor actor, Request request) {
        if (request == null || request.batchId() == null
                || !request.batchId().matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || request.outgoingClipId() == null || request.incomingClipId() == null) {
            throw new IllegalArgumentException("Select a shared video cut and supply a batch UUID");
        }
        var preset = presets.stream().filter(p -> p.id().equals(request.presetId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported transition preset version"));
        var settings = request.settings() == null ? preset.defaults() : request.settings().withDefaults(preset.defaults());
        var duration = validate(settings);
        var baseline = sourcePreflight.resolve(tenant, project, revision, request.baseContentHash());
        var track = baseline.getTracks().stream().filter(t -> t.type() == TrackType.VIDEO)
                .filter(t -> t.clips().stream().anyMatch(c -> id(c).equals(request.outgoingClipId()))
                        && t.clips().stream().anyMatch(c -> id(c).equals(request.incomingClipId())))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Select two placements on the same video track"));
        var outgoing = track.clips().stream().filter(c -> id(c).equals(request.outgoingClipId())).findFirst().orElseThrow();
        var incoming = track.clips().stream().filter(c -> id(c).equals(request.incomingClipId())).findFirst().orElseThrow();
        var cut = incoming.getStartTime();
        var end = cut.add(duration);
        if (!cut.equals(outgoing.getEndTime()) || end.compareTo(incoming.getEndTime()) > 0
                || !timedPicture(outgoing) || !timedPicture(incoming)) {
            throw new IllegalArgumentException("The recipe needs adjacent forward 1× pictures and enough incoming picture after the cut");
        }
        if (incoming.getEffects().stream().anyMatch(e -> SourceEdgeMask.EFFECT_KEY.equals(e.effectKey()))
                || PositionKeys.forClip(baseline.getAutomations(), id(incoming)).isPresent()
                || ScaleKeys.forClip(baseline.getAutomations(), id(incoming)).isPresent()) {
            throw new IllegalArgumentException("This incoming clip already has framing or mask keys. Edit those channels directly.");
        }
        var transform = incoming.getTransform();
        var startPosition = new PositionKeys.Key(cut, transform.positionXMicros(), transform.positionYMicros());
        var endPosition = pushInEndpoint(end, baseline.getMetadata().effectiveCompositionAspectRatio(), transform,
                settings.endScaleMicros(), settings.endOffsetXMicros(), settings.endOffsetYMicros());
        String transitionId = "reveal-" + request.batchId();
        var steps = List.of(
                step("timeline.transition.cross-dissolve.create", id(outgoing), Map.of("transitionId", transitionId,
                        "incomingClipId", id(incoming), "duration", duration.toString())),
                step("timeline.clip.mask.set", id(incoming),
                        new SourceEdgeMask(MediaTime.ZERO, 0, duration, UNIT, settings.featherWidthMicros()).parameters()),
                step("timeline.clip.position.keyframes.set", id(incoming), Map.of("keys", List.of(
                        position(startPosition), position(endPosition)))),
                step("timeline.clip.scale.keyframes.set", id(incoming), Map.of("keys", List.of(
                        Map.of("time", cut.toString(), "multiplierMicros", UNIT),
                        Map.of("time", end.toString(), "multiplierMicros", settings.endScaleMicros())))));
        var command = new TimelineBatchCommand(request.batchId(), revision, request.baseContentHash(), preset.label(), steps);
        var result = batches.previewTimelineCandidate(mapper.toBatchRequest(tenant, project, command),
                OperationBatchContext.preview(actor, null));
        return new Plan(preset.id(), command, result.batchDigest(), result.finalCandidateHash(), result.document(),
                new Settings(duration.toString(), settings.featherWidthMicros(), settings.endScaleMicros(),
                        settings.endOffsetXMicros(), settings.endOffsetYMicros()));
    }

    static PositionKeys.Key pushInEndpoint(MediaTime end, CompositionAspectRatio aspect,
            VideoTransform transform, int zoom, int offsetX, int offsetY) {
        if (transform.pivot() != null) {
            return new PositionKeys.Key(end, positionMicros((long) transform.positionXMicros() + offsetX),
                    positionMicros((long) transform.positionYMicros() + offsetY));
        }
        int angle = Math.abs(transform.rotationMicroDegrees());
        int growth = zoom - UNIT;
        long dx;
        long dy;
        if (angle % (180 * UNIT) == 0) {
            // Preserve the exact fixed-point rounding for an unrotated footprint.
            dx = ((long) transform.scaleXMicros() * growth + UNIT) / (2 * UNIT);
            dy = ((long) transform.scaleYMicros() * growth + UNIT) / (2 * UNIT);
        } else {
            // The aspect pair is a representative pixel raster. Crop selects the
            // source rectangle and does not change the authored destination dimensions.
            double canvasWidth = aspect.numerator();
            double canvasHeight = aspect.denominator();
            double width = canvasWidth * transform.scaleXMicros() / UNIT;
            double height = canvasHeight * transform.scaleYMicros() / UNIT;
            double radians = StrictMath.toRadians(angle / (double) UNIT);
            // Match the preview/render AABB convention, including exact quarter turns.
            double cos = angle == 90 * UNIT ? 0 : Math.abs(StrictMath.cos(radians));
            double sin = angle == 90 * UNIT ? 1 : Math.abs(StrictMath.sin(radians));
            double rotatedWidth = cos * width + sin * height;
            double rotatedHeight = sin * width + cos * height;
            // The top-left anchor moves by half the growth of the rotated footprint.
            dx = Math.round(rotatedWidth * growth / (2 * canvasWidth));
            dy = Math.round(rotatedHeight * growth / (2 * canvasHeight));
        }
        return new PositionKeys.Key(end,
                positionMicros((long) transform.positionXMicros() + offsetX - dx),
                positionMicros((long) transform.positionYMicros() + offsetY - dy));
    }

    private static int positionMicros(long micros) {
        if (micros < -PositionKeys.LIMIT || micros > PositionKeys.LIMIT) {
            throw new IllegalArgumentException("Push-in framing would exceed the supported position bounds");
        }
        return (int) micros;
    }

    private static Map<String, Object> position(PositionKeys.Key key) {
        return Map.of("time", key.time().toString(), "xMicros", key.xMicros(), "yMicros", key.yMicros());
    }

    private static TimelineOperationStep step(String definition, String clip, Map<String, Object> p) {
        return new TimelineOperationStep(definition, "1.0",
                new TimelineBatchCommand.Target(clip, null, null, null, null), p, null);
    }

    private static boolean timedPicture(TimelineClip clip) {
        return "MEDIA_STREAM".equals(clip.getSourceKind())
                && ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping());
    }

    private static String id(TimelineClip clip) { return clip.getClipId().value(); }

    private static MediaTime validate(Settings settings) {
        if (settings.duration() == null || !settings.duration().matches("[0-9]{1,8}(/[1-9][0-9]{0,7})?")
                || !inRange(settings.featherWidthMicros(), 0, SourceEdgeMask.MAX_FEATHER_WIDTH)
                || !inRange(settings.endScaleMicros(), UNIT, 1_250_000)
                || !inRange(settings.endOffsetXMicros(), -250_000, 250_000)
                || !inRange(settings.endOffsetYMicros(), -250_000, 250_000)) {
            throw new IllegalArgumentException("Use exact reveal seconds, source feather 0–500000, zoom 1.00–1.25 and offsets within ±25%");
        }
        var duration = MediaTime.parse(settings.duration().contains("/") ? settings.duration() : settings.duration() + "/1");
        if (!duration.isGreaterThan(MediaTime.ZERO) || duration.isGreaterThan(MediaTime.ofRational(4, 1))) {
            throw new IllegalArgumentException("Reveal duration must be above zero and at most four seconds");
        }
        return duration;
    }

    private static boolean inRange(Integer value, int min, int max) {
        return value != null && value >= min && value <= max;
    }

    private static List<Preset> loadCatalog() {
        var mapper = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
        try (var file = TransitionCompositionRecipe.class.getResourceAsStream(
                "/transition-compositions/source-feather-dissolve.v1.json")) {
            if (file == null) throw new IllegalStateException("Transition composition data is missing");
            var catalog = mapper.readValue(file, Catalog.class);
            if (!SCHEMA.equals(catalog.schema()) || catalog.presets() == null || catalog.presets().isEmpty()
                    || catalog.presets().size() > 16 || catalog.presets().stream().map(Preset::id).distinct().count() != catalog.presets().size()) {
                throw new IllegalStateException("Invalid transition composition catalog");
            }
            for (var preset : catalog.presets()) {
                if (!preset.id().matches("[a-z][a-z0-9-]{1,47}\\.v[1-9][0-9]*")
                        || preset.label().isBlank() || preset.label().length() > 80) {
                    throw new IllegalStateException("Invalid versioned transition preset");
                }
                validate(preset.defaults());
            }
            return List.copyOf(catalog.presets());
        } catch (IOException invalid) {
            throw new IllegalStateException("Cannot read transition composition data", invalid);
        }
    }
}
