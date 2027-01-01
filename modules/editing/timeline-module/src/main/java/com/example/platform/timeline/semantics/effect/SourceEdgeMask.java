package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import java.math.BigDecimal;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** Linear right edge in millionths of the native picture width. Times use the authored clip clock. */
public record SourceEdgeMask(MediaTime firstTime, int firstEdgeMicros, MediaTime lastTime, int lastEdgeMicros,
                             int featherWidthMicros) {
    public static final String EFFECT_KEY = "video.mask.source-x.v1";

    public static final int MAX_FEATHER_WIDTH = 500_000;

    public SourceEdgeMask(MediaTime firstTime, int firstEdgeMicros, MediaTime lastTime, int lastEdgeMicros) {
        this(firstTime, firstEdgeMicros, lastTime, lastEdgeMicros, 0);
    }

    public SourceEdgeMask {
        if (featherWidthMicros < 0 || featherWidthMicros > MAX_FEATHER_WIDTH) {
            throw new IllegalArgumentException("Mask feather width must be from 0 to 500000 source millionths");
        }
        if (firstTime.ticks() < 0 || !firstTime.isLessThan(lastTime)
                || firstEdgeMicros < 0 || firstEdgeMicros > 1_000_000 || lastEdgeMicros < 0 || lastEdgeMicros > 1_000_000) {
            throw new IllegalArgumentException("Use increasing clip-local mask times and edges within the source picture");
        }
    }

    public Map<String, Object> parameters() {
        Map<String, Object> keys = Map.of("firstTime", firstTime.toString(), "firstEdgeMicros", firstEdgeMicros,
                "lastTime", lastTime.toString(), "lastEdgeMicros", lastEdgeMicros);
        if (featherWidthMicros == 0) return keys;
        var feathered = new HashMap<>(keys);
        feathered.put("featherWidthMicros", featherWidthMicros);
        return Map.copyOf(feathered);
    }

    public static SourceEdgeMask fromParameters(Map<String, Object> p) {
        var keys = new HashSet<>(p.keySet());
        keys.remove("featherWidthMicros");
        if (!keys.equals(Set.of("firstTime", "firstEdgeMicros", "lastTime", "lastEdgeMicros"))
                || !(p.get("firstTime") instanceof String start) || !(p.get("lastTime") instanceof String end)
                || !(p.get("firstEdgeMicros") instanceof Number left) || !(p.get("lastEdgeMicros") instanceof Number right)
                || !(p.getOrDefault("featherWidthMicros", 0) instanceof Number feather)) {
            throw new IllegalArgumentException("Invalid source mask parameters");
        }
        try {
            return new SourceEdgeMask(MediaTime.parse(start), new BigDecimal(left.toString()).intValueExact(),
                    MediaTime.parse(end), new BigDecimal(right.toString()).intValueExact(), new BigDecimal(feather.toString()).intValueExact());
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Mask edges and feather width require integral source millionths", ex);
        }
    }

    public String samples() {
        return firstTime + "@" + firstEdgeMicros + "~" + lastTime + "@" + lastEdgeMicros
                + (featherWidthMicros == 0 ? "" : "!" + featherWidthMicros);
    }

    public static SourceEdgeMask parseSamples(String text) {
        String[] suffix = text.split("!", -1);
        String[] values = suffix[0].split("[@~]", -1);
        if (values.length != 4 || suffix.length > 2) throw new IllegalArgumentException("Invalid mask samples");
        var result = new SourceEdgeMask(MediaTime.parse(values[0]), Integer.parseInt(values[1]),
                MediaTime.parse(values[2]), Integer.parseInt(values[3]), suffix.length == 2 ? Integer.parseInt(suffix[1]) : 0);
        if (!text.equals(result.samples())) throw new IllegalArgumentException("Noncanonical mask samples");
        return result;
    }
}
