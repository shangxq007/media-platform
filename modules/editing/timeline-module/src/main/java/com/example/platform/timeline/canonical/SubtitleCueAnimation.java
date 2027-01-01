package com.example.platform.timeline.canonical;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigInteger;

/**
 * Whole-cue envelope v1. For t in the saved half-open cue interval [s,e),
 * entrance progress is clamp((t-s)/in,0,1), exit alpha is
 * 1-clamp((t-(e-out))/out,0,1). A slide adds 5% of the output height times
 * (1-entrance progress) to the authored pose. A fade multiplies authored
 * opacity. Duration and progress do not depend on the output frame rate.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SubtitleCueAnimation(String format, Entrance entrance, String entranceDuration,
                                   Exit exit, String exitDuration) {
    public static final String FORMAT = "subtitle-cue-animation-v1";
    public static final int SLIDE_HEIGHT_MICROS = 50_000;
    public static final String POSITIVE_RATIONAL = "[1-9][0-9]{0,18}/[1-9][0-9]{0,18}";
    private static final long MAX_EDITOR_INTEGER = 9_007_199_254_740_991L;
    public enum Entrance { NONE, FADE_IN, SLIDE_UP }
    public enum Exit { NONE, FADE_OUT }

    public SubtitleCueAnimation {
        if (!FORMAT.equals(format)) throw new IllegalArgumentException("Unsupported subtitle animation format");
        if (entrance == null || exit == null) throw new IllegalArgumentException("Choose subtitle entrance and exit effects");
        entranceDuration = exactDuration(entranceDuration, entrance != Entrance.NONE);
        exitDuration = exactDuration(exitDuration, exit != Exit.NONE);
    }

    private static String exactDuration(String value, boolean active) {
        if (!active) {
            if (value != null) throw new IllegalArgumentException("Inactive subtitle animation must omit its duration");
            return null;
        }
        if (value == null || !value.matches(POSITIVE_RATIONAL)) {
            throw new IllegalArgumentException("Active subtitle animation duration must be a positive rational");
        }
        var time = MediaTime.parse(value);
        if (time.ticks() > MAX_EDITOR_INTEGER || time.timeScale() > MAX_EDITOR_INTEGER) {
            throw new IllegalArgumentException("Subtitle animation duration cannot be read exactly by the editor");
        }
        return time.toString();
    }

    public boolean active() { return entrance != Entrance.NONE || exit != Exit.NONE; }

    public void requireInside(MediaTime duration) {
        var in = entranceDuration == null ? MediaTime.ZERO : MediaTime.parse(entranceDuration);
        var out = exitDuration == null ? MediaTime.ZERO : MediaTime.parse(exitDuration);
        // Do not narrow the interval sum before comparing it to the cue duration.
        var left = BigInteger.valueOf(in.ticks()).multiply(BigInteger.valueOf(out.timeScale()))
                .add(BigInteger.valueOf(out.ticks()).multiply(BigInteger.valueOf(in.timeScale())))
                .multiply(BigInteger.valueOf(duration.timeScale()));
        var right = BigInteger.valueOf(duration.ticks()).multiply(BigInteger.valueOf(in.timeScale()))
                .multiply(BigInteger.valueOf(out.timeScale()));
        if (left.compareTo(right) > 0) {
            throw new IllegalArgumentException("Subtitle entrance and exit durations together exceed the cue interval");
        }
    }

    public String canonical() {
        return format + ";" + entrance + ";" + (entranceDuration == null ? "0" : entranceDuration)
                + ";" + exit + ";" + (exitDuration == null ? "0" : exitDuration);
    }
}
