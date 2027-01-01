package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationKeyframe;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import static com.example.platform.timeline.semantics.effect.PictureChannel.Property;

/** Canonical numeric channels for a single picture placement, in local time. */
public record PictureAnimation(List<PictureChannel> channels) {
    public PictureAnimation {
        var seen = EnumSet.noneOf(Property.class);
        for (var channel : channels) {
            if (!seen.add(channel.property())) throw new IllegalArgumentException("Duplicate " + channel.property() + " channel");
        }
        boolean uniform = channels.stream().anyMatch(c -> c.property() == Property.ZOOM && !c.keys().isEmpty());
        if (uniform && channels.stream().anyMatch(c -> !c.keys().isEmpty()
                && (c.property() == Property.SCALE_X || c.property() == Property.SCALE_Y))) {
            throw new IllegalArgumentException("Clear uniform zoom or independent scale keys in the same reviewed edit");
        }
        channels = channels.stream().sorted(Comparator.comparing(PictureChannel::property)).toList();
    }

    public void requireFits(MediaTime duration, VideoTransform transform) {
        for (var channel : channels) channel.requireFits(duration, transform);
    }

    public static boolean belongs(CanonicalAutomationCurve c, String clipId, String opacityTarget) {
        if (c.parameterPath().startsWith("mask.v1.")) return c.targetEntityId().equals(PictureLayer.owner(clipId))
                && c.valueType().equals(PictureChannel.VALUE_TYPE);
        if (c.parameterPath().equals(Property.OPACITY.path())) return c.targetEntityId().equals(opacityTarget);
        return c.targetEntityId().equals(clipId) && (c.valueType().equals(PictureChannel.VALUE_TYPE)
                || PositionKeys.isPosition(c) || ScaleKeys.isScale(c));
    }

    public static String opacityTarget(TimelineClip clip) {
        return clip.getEffects().stream().filter(e -> BasicVideoEffect.EFFECT_KEY.equals(e.effectKey()))
                .map(e -> e.id()).findFirst().orElse(null);
    }

    public static Optional<PictureAnimation> forClip(List<CanonicalAutomationCurve> curves, TimelineClip clip) {
        return localProjection(curves, clip.getClipId().value(), opacityTarget(clip), clip.getStartTime());
    }

    /** Move preserves placement phase. Trim preserves the phase of the surviving timeline interval. */
    public static List<CanonicalAutomationCurve> retime(List<CanonicalAutomationCurve> curves,
            TimelineClip before, TimelineClip after, boolean trim) {
        String id = before.getClipId().value();
        String opacity = opacityTarget(before);
        return curves.stream().map(curve -> {
            if (!belongs(curve, id, opacity)) return curve;
            boolean local = curve.valueType().equals(PictureChannel.VALUE_TYPE);
            var shifted = curve.keyframes().stream().map(key -> {
                // Moves preserve the offset within the clip, even when the destination is earlier.
                // Trims preserve absolute time and still reject any key outside the surviving interval.
                MediaTime absolute;
                if (trim) {
                    absolute = local ? before.getStartTime().add(key.time()) : key.time();
                } else {
                    var offset = local ? key.time() : key.time().subtract(before.getStartTime());
                    absolute = after.getStartTime().add(offset);
                }
                if (absolute.compareTo(after.getStartTime()) < 0 || absolute.compareTo(after.getEndTime()) >= 0) {
                    throw new IllegalArgumentException(curve.parameterPath() + " key would fall outside the trimmed placement");
                }
                if (local && !trim) return key;
                var time = local ? absolute.subtract(after.getStartTime()) : absolute;
                return time.equals(key.time()) ? key : new CanonicalAutomationKeyframe(
                        key.keyframeId(), time, key.value(), key.interpolation());
            }).toList();
            return shifted.equals(curve.keyframes()) ? curve : new CanonicalAutomationCurve(curve.automationId(),
                    curve.targetEntityId(), curve.parameterPath(), curve.valueType(), curve.extrapolation(), shifted);
        }).toList();
    }

    /** Old documents retain their original physical projection and render fingerprints. */
    public static Optional<PictureAnimation> localProjection(List<CanonicalAutomationCurve> curves,
            String clipId, String opacityTarget, MediaTime start) {
        return localProjection(curves, clipId, opacityTarget, start, false);
    }

    public static Optional<PictureAnimation> localProjection(List<CanonicalAutomationCurve> curves,
            String clipId, String opacityTarget, MediaTime start, boolean sourceShape) {
        var bound = curves.stream().filter(c -> belongs(c, clipId, opacityTarget)).toList();
        // Clearing one axis of a historical pair leaves its sibling on the original absolute clock.
        boolean independent = bound.stream().anyMatch(c -> c.valueType().equals(PictureChannel.VALUE_TYPE))
                || bound.stream().filter(PositionKeys::isPosition).count() == 1;
        if (!independent && (!sourceShape || bound.isEmpty())) return Optional.empty();
        return Optional.of(new PictureAnimation(bound.stream().map(c -> PictureChannel.read(c, start)).toList()));
    }

    public static PictureAnimation parseSamples(String text) {
        if (text.length() > 24_000) throw new IllegalArgumentException("Oversized picture animation");
        var channels = new java.util.ArrayList<PictureChannel>();
        for (var token : text.split("~", -1)) {
            var pair = token.split("=", -1);
            if (pair.length != 2) throw new IllegalArgumentException("Invalid picture channel encoding");
            var keys = new java.util.ArrayList<PictureChannel.Key>();
            for (var fields : pair[1].split("[|]", -1)) {
                var sample = fields.split("@", -1);
                if (sample.length != 3) throw new IllegalArgumentException("Invalid picture key encoding");
                keys.add(new PictureChannel.Key(MediaTime.parse(sample[0]), Double.parseDouble(sample[1]), IntervalEasing.parse(sample[2])));
            }
            channels.add(new PictureChannel(Property.valueOf(pair[0]), keys));
        }
        var animation = new PictureAnimation(channels);
        if (!animation.samples().equals(text)) throw new IllegalArgumentException("Noncanonical picture animation");
        return animation;
    }

    public String samples() {
        return channels.stream().map(PictureChannel::samples).collect(java.util.stream.Collectors.joining("~"));
    }
}
