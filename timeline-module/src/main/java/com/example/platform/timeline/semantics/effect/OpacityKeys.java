package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationKeyframe;
import java.util.List;
import java.util.Objects;

/** Piecewise linear samples in absolute timeline time, with held endpoints. */
public record OpacityKeys(List<Key> keys) {
    public static final int MAX_KEYS = 16;

    public record Key(MediaTime time, double value) {
        public Key {
            Objects.requireNonNull(time);
            if (time.ticks() < 0 || !(value >= 0 && value <= 1))
                throw new IllegalArgumentException("Invalid opacity sample");
        }
    }

    public OpacityKeys {
        keys = List.copyOf(keys);
        if (keys.size() < 2 || keys.size() > MAX_KEYS)
            throw new IllegalArgumentException("Opacity requires two to sixteen samples");
        for (int i = 1; i < keys.size(); i++)
            if (!keys.get(i - 1).time().isLessThan(keys.get(i).time()))
                throw new IllegalArgumentException("Opacity times must strictly increase");
    }

    public OpacityKeys(MediaTime firstTime, double firstValue, MediaTime lastTime, double lastValue) {
        this(List.of(new Key(firstTime, firstValue), new Key(lastTime, lastValue)));
    }

    public MediaTime firstTime() { return keys.getFirst().time(); }
    public MediaTime lastTime() { return keys.getLast().time(); }
    public double firstValue() { return keys.getFirst().value(); }
    public double lastValue() { return keys.getLast().value(); }

    public String canonicalSamples() {
        return keys.stream().map(k -> k.time() + "@" + k.value())
                .collect(java.util.stream.Collectors.joining("~"));
    }

    public static OpacityKeys parseSamples(String encoded) {
        if (encoded.length() > MAX_KEYS * 66) throw new IllegalArgumentException("Oversized opacity curve");
        var samples = new java.util.ArrayList<Key>();
        for (String sample : encoded.split("~", -1)) {
            var pair = sample.split("@", -1);
            if (pair.length != 2) throw new IllegalArgumentException("Invalid opacity sample");
            samples.add(new Key(MediaTime.parse(pair[0]), Double.parseDouble(pair[1])));
        }
        var result = new OpacityKeys(samples);
        if (!encoded.equals(result.canonicalSamples())) throw new IllegalArgumentException("Noncanonical opacity samples");
        return result;
    }

    public void requireInside(MediaTime start, MediaTime end) {
        if (firstTime().isLessThan(start) || !lastTime().isLessThan(end))
            throw new IllegalArgumentException("Opacity keys must be inside the visible clip interval");
    }

    public static OpacityKeys from(CanonicalAutomationCurve curve) {
        if (!curve.valueType().equals("float") || !curve.extrapolation().equals("HOLD")
                || curve.keyframes().stream().anyMatch(key -> !key.interpolation().equals("LINEAR")))
            throw new IllegalArgumentException("Opacity requires linear float keys and hold extrapolation");
        return new OpacityKeys(curve.keyframes().stream().map(k -> new Key(k.time(), k.value())).toList());
    }

    public CanonicalAutomationCurve curve(String id, String target, CanonicalAutomationCurve previous) {
        if (previous == null) return curve(id, target, id + "-1", id + "-2");
        var old = previous.keyframes();
        if (keys.size() == 2 && old.size() == 2)
            return curve(id, target, old.getFirst().keyframeId(), old.getLast().keyframeId());
        var ids = old.stream().map(CanonicalAutomationKeyframe::keyframeId).collect(java.util.stream.Collectors.toSet());
        var frames = new java.util.ArrayList<CanonicalAutomationKeyframe>();
        for (var key : keys) {
            String keyId = old.stream().filter(k -> k.time().equals(key.time()))
                    .map(CanonicalAutomationKeyframe::keyframeId).findFirst().orElse(null);
            if (keyId == null) {
                keyId = id + "-t" + key.time().ticks() + "-" + key.time().timeScale();
                while (!ids.add(keyId)) keyId += "-new";
            }
            frames.add(new CanonicalAutomationKeyframe(keyId, key.time(), key.value(), "LINEAR"));
        }
        return new CanonicalAutomationCurve(id, target, "opacity", "float", "HOLD", frames);
    }

    public CanonicalAutomationCurve curve(String id, String target, String firstId, String lastId) {
        var frames = new java.util.ArrayList<CanonicalAutomationKeyframe>();
        for (int i = 0; i < keys.size(); i++) {
            var key = keys.get(i);
            String keyId = i == 0 ? firstId : i == keys.size() - 1 ? lastId : id + "-interior-" + i;
            frames.add(new CanonicalAutomationKeyframe(keyId, key.time(), key.value(), "LINEAR"));
        }
        return new CanonicalAutomationCurve(id, target, "opacity", "float", "HOLD", frames);
    }
}
