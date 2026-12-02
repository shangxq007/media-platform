package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/** Linear right edge in millionths of the native picture width. Times use the authored clip clock. */
public record SourceEdgeMask(MediaTime firstTime, int firstEdgeMicros, MediaTime lastTime, int lastEdgeMicros) {
    public static final String EFFECT_KEY = "video.mask.source-x.v1";

    public SourceEdgeMask {
        if (firstTime.ticks() < 0 || !firstTime.isLessThan(lastTime)
                || firstEdgeMicros < 0 || firstEdgeMicros > 1_000_000 || lastEdgeMicros < 0 || lastEdgeMicros > 1_000_000) {
            throw new IllegalArgumentException("Use increasing clip-local mask times and edges within the source picture");
        }
    }

    public Map<String, Object> parameters() {
        return Map.of("firstTime", firstTime.toString(), "firstEdgeMicros", firstEdgeMicros,
                "lastTime", lastTime.toString(), "lastEdgeMicros", lastEdgeMicros);
    }

    public static SourceEdgeMask fromParameters(Map<String, Object> p) {
        if (!p.keySet().equals(Set.of("firstTime", "firstEdgeMicros", "lastTime", "lastEdgeMicros"))
                || !(p.get("firstTime") instanceof String start) || !(p.get("lastTime") instanceof String end)
                || !(p.get("firstEdgeMicros") instanceof Number left) || !(p.get("lastEdgeMicros") instanceof Number right)) {
            throw new IllegalArgumentException("Invalid source mask parameters");
        }
        try {
            return new SourceEdgeMask(MediaTime.parse(start), new BigDecimal(left.toString()).intValueExact(),
                    MediaTime.parse(end), new BigDecimal(right.toString()).intValueExact());
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Mask edges require integral source millionths", ex);
        }
    }

    public String samples() {
        return firstTime + "@" + firstEdgeMicros + "~" + lastTime + "@" + lastEdgeMicros;
    }

    public static SourceEdgeMask parseSamples(String text) {
        String[] values = text.split("[@~]", -1);
        if (values.length != 4) throw new IllegalArgumentException("Invalid mask samples");
        var result = new SourceEdgeMask(MediaTime.parse(values[0]), Integer.parseInt(values[1]),
                MediaTime.parse(values[2]), Integer.parseInt(values[3]));
        if (!text.equals(result.samples())) throw new IllegalArgumentException("Noncanonical mask samples");
        return result;
    }
}
