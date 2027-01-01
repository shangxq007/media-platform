package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationKeyframe;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** One editable numeric placement channel on its exact local animation clock. */
public record PictureChannel(Property property, List<Key> keys) {
    public static final String VALUE_TYPE = "picture-scalar-local-v1";
    public static final int MAX_KEYS = 16;

    public enum Property {
        POSITION_X(PositionKeys.X, -16_000_000, 16_000_000),
        POSITION_Y(PositionKeys.Y, -16_000_000, 16_000_000),
        ZOOM(ScaleKeys.PATH, 1, ScaleKeys.MAX_MULTIPLIER),
        SCALE_X("transform.scaleXMicros", 1, 10_000_000),
        SCALE_Y("transform.scaleYMicros", 1, 10_000_000),
        ROTATION("transform.rotationMicroDegrees", -3_600_000_000L, 3_600_000_000L),
        OPACITY("opacity", 0, 1),
        MASK_CENTER_X("mask.v1.centerXMicros", -16_000_000, 16_000_000),
        MASK_CENTER_Y("mask.v1.centerYMicros", -16_000_000, 16_000_000),
        MASK_WIDTH("mask.v1.widthMicros", 1, 16_000_000),
        MASK_HEIGHT("mask.v1.heightMicros", 1, 16_000_000),
        MASK_ANGLE("mask.v1.angleMicroDegrees", -3_600_000_000L, 3_600_000_000L),
        MASK_FEATHER("mask.v1.featherMicros", 0, 500_000);
        private final String path;
        private final long min, max;
        Property(String path, long min, long max) { this.path = path; this.min = min; this.max = max; }
        public long minimum() { return min; }
        public long maximum() { return max; }
        public boolean isMask() { return path.startsWith("mask.v1."); }
        public String path() { return path; }
        public static Property fromPath(String path) {
            for (var p : values()) if (p.path.equals(path)) return p;
            throw new IllegalArgumentException("Unknown picture channel " + path);
        }
    }

    public record Key(MediaTime time, double value, IntervalEasing easing) {
        public Key {
            Objects.requireNonNull(time);
            Objects.requireNonNull(easing);
        }
    }

    public PictureChannel {
        Objects.requireNonNull(property);
        keys = List.copyOf(keys);
        if (keys.size() > MAX_KEYS) throw new IllegalArgumentException(property + " exceeds 16 keys");
        MediaTime previous = null;
        for (var key : keys) {
            if (key.time().ticks() < 0 || previous != null && previous.compareTo(key.time()) >= 0) {
                throw new IllegalArgumentException(property + " needs unique, increasing nonnegative local key times");
            }
            double value = key.value();
            if (!Double.isFinite(value) || value < property.min || value > property.max
                    || property != Property.OPACITY && value != Math.rint(value)) {
                throw new IllegalArgumentException(property + " value outside its precision or range");
            }
            previous = key.time();
        }
        if (!keys.isEmpty() && !keys.getLast().easing().equals(IntervalEasing.LINEAR)) {
            throw new IllegalArgumentException(property + " last key has no outgoing interval");
        }
    }

    public void requireFits(MediaTime duration, VideoTransform transform) {
        if (!keys.isEmpty() && keys.getLast().time().compareTo(duration) >= 0) {
            throw new IllegalArgumentException(property + " key outside the half-open placement");
        }
        if (property == Property.ZOOM) {
            double lower = Math.ceil(1_000_000d / Math.min(transform.scaleXMicros(), transform.scaleYMicros()));
            long upper = ScaleKeys.MAX_MULTIPLIER / Math.max(transform.scaleXMicros(), transform.scaleYMicros());
            if (keys.stream().anyMatch(k -> k.value() < lower || k.value() > upper)) {
                throw new IllegalArgumentException("ZOOM exceeds the effective scale axis limits");
            }
        }
    }

    public static PictureChannel read(CanonicalAutomationCurve curve, MediaTime start) {
        boolean local = curve.valueType().equals(VALUE_TYPE);
        if (!local && !curve.valueType().equals("float") || !curve.extrapolation().equals("HOLD") || curve.keyframes().isEmpty()) {
            throw new IllegalArgumentException("Invalid " + curve.parameterPath() + " channel type or extrapolation");
        }
        return new PictureChannel(Property.fromPath(curve.parameterPath()), curve.keyframes().stream()
                .map(k -> new Key(local ? k.time() : k.time().subtract(start), k.value(), IntervalEasing.parse(k.interpolation()))).toList());
    }

    public CanonicalAutomationCurve bind(String target, CanonicalAutomationCurve previous, MediaTime start) {
        String id = previous == null ? "motion-" + property.name() + "-" + target : previous.automationId();
        var oldIds = new java.util.HashMap<MediaTime, String>();
        var used = new HashSet<String>();
        if (previous != null) for (var k : previous.keyframes()) {
            oldIds.put(VALUE_TYPE.equals(previous.valueType()) ? k.time() : k.time().subtract(start), k.keyframeId());
            used.add(k.keyframeId());
        }
        var frames = new java.util.ArrayList<CanonicalAutomationKeyframe>();
        for (var k : keys) {
            String keyId = oldIds.get(k.time());
            if (keyId == null) {
                keyId = id + "/" + k.time();
                while (!used.add(keyId)) keyId += "-new";
            }
            frames.add(new CanonicalAutomationKeyframe(keyId, k.time(), k.value(), k.easing().canonical()));
        }
        return new CanonicalAutomationCurve(id, target, property.path(), VALUE_TYPE, "HOLD", frames);
    }

    public String samples() {
        return property.name() + "=" + keys.stream().map(k -> k.time() + "@" + k.value() + "@" + k.easing().canonical())
                .collect(java.util.stream.Collectors.joining("|"));
    }
}
