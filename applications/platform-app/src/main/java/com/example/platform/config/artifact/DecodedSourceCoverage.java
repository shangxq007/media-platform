package com.example.platform.config.artifact;

import com.example.platform.artifact.contract.ArtifactSourceFacts.DecodedCoverage;
import com.example.platform.artifact.contract.ArtifactSourceFacts.PlaybackInterval;
import com.example.platform.config.media.SourcePlaybackClock;
import com.example.platform.config.media.SourcePlaybackClock.Fraction;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;

/** Uses decoder observations, never audio energy or a demuxer's stretched audio packet duration. */
final class DecodedSourceCoverage {
    private DecodedSourceCoverage() {}

    static DecodedCoverage read(JsonNode frames, JsonNode stream, Fraction origin, PlaybackInterval bounds) {
        if (origin == null || bounds == null || !SourcePlaybackClock.timedMedia(stream) || !frames.isArray()) return null;
        if (stream.path("unverifiedSampleClock").asBoolean(false)) return null;
        int index = stream.path("index").asInt(-1);
        if (index < 0) return null;
        boolean audio = "audio".equals(stream.path("codec_type").asText());
        long rate = audio ? stream.path("sample_rate").asLong(0) : 0;
        if (audio && rate <= 0) return null;
        var collected = new ArrayList<PlaybackInterval>();
        try {
            Fraction tick = SourcePlaybackClock.tick(stream);
            Fraction lower = Fraction.of(bounds.start()), upper = Fraction.of(bounds.end());
            for (var frame : frames) {
                if (frame.path("stream_index").asInt(-1) != index) continue;
                JsonNode pts = frame.path("pts");
                if (!pts.isIntegralNumber() || !pts.canConvertToLong()) return null;
                Fraction start = (audio && frame.path("sample_pts").isIntegralNumber()
                        ? Fraction.of(frame.get("sample_pts").longValue(),rate)
                        : tick.multiply(Fraction.of(pts.longValue(), 1))).subtract(origin);
                // A decoder may emit priming/tail padding. The declared presentation hull
                // is only a clipping fence. It cannot add samples or bridge a hole.
                if (start.compareTo(upper) >= 0) continue;
                JsonNode units = audio ? frame.path("nb_samples") : frame.path("duration");
                if (!audio && !units.isIntegralNumber()) units = frame.path("pkt_duration");
                if (!units.isIntegralNumber() || !units.canConvertToLong() || units.longValue() <= 0) return null;
                if (audio && frame.has("sample_rate") && frame.path("sample_rate").asLong(0) != rate) return null;
                Fraction length = audio ? Fraction.of(units.longValue(), rate) : tick.multiply(Fraction.of(units.longValue(), 1));
                Fraction end = start.add(length);
                if (end.compareTo(lower) <= 0) continue;
                if (start.compareTo(lower) < 0) start = lower;
                if (end.compareTo(upper) > 0) end = upper;
                collected.add(new PlaybackInterval(start.mediaTime(), end.mediaTime()));
            }
        } catch (IOException | IllegalArgumentException | ArithmeticException invalid) {
            return null;
        }
        if (collected.isEmpty()) return null;
        collected.sort(Comparator.comparing(PlaybackInterval::start));
        var merged = new ArrayList<PlaybackInterval>();
        for (var span : collected) {
            if (merged.isEmpty() || merged.getLast().end().compareTo(span.start()) < 0) {
                if (merged.size() == DecodedCoverage.MAX_INTERVALS) return null;
                merged.add(span);
            } else if (merged.getLast().end().compareTo(span.end()) < 0) {
                merged.set(merged.size() - 1, new PlaybackInterval(merged.getLast().start(), span.end()));
            }
        }
        return new DecodedCoverage(merged);
    }
}
