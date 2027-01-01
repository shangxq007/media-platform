package com.example.platform.config.media;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigInteger;

/** Exact common origin for source playback. Attached pictures do not establish the clock. */
public final class SourcePlaybackClock {
    private SourcePlaybackClock() {}

    public static boolean timedMedia(JsonNode stream) {
        String kind = stream.path("codec_type").asText();
        return ("video".equals(kind) || "audio".equals(kind))
                && stream.path("disposition").path("attached_pic").asInt() == 0;
    }

    public static Fraction origin(JsonNode streams) throws IOException {
        Fraction origin = null;
        for (var stream : streams) {
            if (!timedMedia(stream)) continue;
            Fraction start = start(stream);
            if (origin == null || start.compareTo(origin) < 0) origin = start;
        }
        if (origin == null) throw new IOException("Source playback origin unavailable");
        return origin;
    }

    public static Fraction start(JsonNode stream) throws IOException {
        var pts = stream.path("start_pts");
        if (!pts.isIntegralNumber() || !pts.canConvertToLong()) throw new IOException("Source playback origin unavailable");
        return tick(stream).multiply(Fraction.of(pts.longValue(), 1));
    }

    public static Fraction tick(JsonNode stream) throws IOException {
        String timeBase = stream.path("time_base").asText();
        if (!timeBase.matches("[1-9][0-9]*/[1-9][0-9]*")) throw new IOException("Source time base unavailable");
        String[] scale = timeBase.split("/");
        try {
            return Fraction.of(Long.parseLong(scale[0]), Long.parseLong(scale[1]));
        } catch (NumberFormatException invalid) {
            throw new IOException("Source time base unavailable", invalid);
        }
    }

    /** Signed fractions until subtracting the common origin yields nonnegative MediaTime. */
    public record Fraction(BigInteger numerator, BigInteger denominator) implements Comparable<Fraction> {
        public Fraction {
            if (denominator.signum() <= 0) throw new IllegalArgumentException("positive time base required");
            BigInteger divisor = numerator.gcd(denominator);
            numerator = numerator.divide(divisor);
            denominator = denominator.divide(divisor);
        }
        public static Fraction of(long n, long d) {
            return new Fraction(BigInteger.valueOf(n), BigInteger.valueOf(d));
        }
        public static Fraction of(MediaTime time) {
            return of(time.ticks(), time.timeScale());
        }
        public Fraction add(Fraction other) {
            return new Fraction(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                    denominator.multiply(other.denominator));
        }
        public Fraction subtract(Fraction other) {
            return add(new Fraction(other.numerator.negate(), other.denominator));
        }
        public Fraction multiply(Fraction other) {
            return new Fraction(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
        }
        public MediaTime mediaTime() {
            return MediaTime.ofTicks(numerator.longValueExact(), denominator.longValueExact());
        }
        @Override public int compareTo(Fraction other) {
            return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
        }
        @Override public String toString() {
            return numerator + "/" + denominator;
        }
    }
}
