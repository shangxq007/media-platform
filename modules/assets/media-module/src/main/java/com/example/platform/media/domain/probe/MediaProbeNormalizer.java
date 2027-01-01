package com.example.platform.media.domain.probe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.platform.media.domain.stream.MediaStream;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.media.domain.stream.StreamKind;
import com.example.platform.media.domain.description.SourceAudioDescription;
import com.example.platform.media.domain.description.SourceColorDescription;
import com.example.platform.media.domain.description.SourceVideoDescription;
import com.example.platform.media.domain.time.TimeBase;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * INGEST_NORMALIZATION_BOUNDARY_V1 — single normalization implementation.
 *
 * <p>Parses a provider ffprobe-style raw observation into the canonical
 * source structural model. All time/rate values become EXACT rationals from
 * the observation's own decimal/fraction strings — no double round-trip.
 * Unknown values are absent; sentinel values are rejected.
 */
public final class MediaProbeNormalizer {

    private static final Pattern RATIONAL = Pattern.compile("^(-?\\d+)\\s*/\\s*(\\d+)$");

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    /** Normalize real sandbox output with explicit stream indices, never a guessed source pin. */
    public NormalizedMediaProbe normalizeSource(JsonNode source, ArtifactId artifactId) {
        validateStreams(source, true);
        return normalize(source, artifactId, false, false);
    }

    private static void validateStreams(JsonNode source, boolean sandbox) {
        if (source == null || !source.path("streams").isArray() || source.path("streams").isEmpty()) {
            throw new IllegalArgumentException("Missing media stream facts");
        }
        // Older raw observations sometimes omit every index. Never mix that order with explicit IDs.
        boolean indexed = sandbox || source.path("streams").path(0).has("index");
        var indices = new java.util.HashSet<Integer>();
        for (JsonNode stream : source.path("streams")) {
            if (!indexed && !stream.has("index")) continue;
            var index = stream.path("index");
            if (!indexed || !index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                    || !indices.add(index.intValue())) {
                throw new IllegalArgumentException("Missing or ambiguous media stream index");
            }
        }
    }

    public NormalizedMediaProbe normalize(MediaProbeObservation observation, ArtifactId artifactId) {
        if (observation == null || !observation.valid()) {
            return new NormalizedMediaProbe(artifactId, null, null, false,
                    observation != null && observation.clientExportCompatible(),
                    true, List.of());
        }
        try {
            JsonNode source = MAPPER.readTree(observation.rawPayload());
            validateStreams(source, false);
            return normalize(source, artifactId,
                    observation.clientExportCompatible(), observation.normalizeRequired());
        } catch (java.io.IOException | IllegalArgumentException malformed) {
            return new NormalizedMediaProbe(artifactId, null, null, false,
                    observation.clientExportCompatible(), true, List.of());
        }
    }

    private static NormalizedMediaProbe normalize(JsonNode source, ArtifactId artifactId,
                                                   boolean compatible, boolean required) {
        JsonNode format = source.path("format");
        String seconds = textOrNull(format, "duration");
        MediaTime duration = seconds == null ? null
                : com.example.platform.shared.time.ExactDecimalSeconds.toMediaTime(seconds);
        var streams = new ArrayList<MediaStream>();
        boolean variable = false;
        for (JsonNode raw : source.path("streams")) {
            MediaStream stream = stream(raw, artifactId, raw.path("index").asInt(streams.size()));
            variable |= stream.isVfr();
            streams.add(stream);
        }
        return new NormalizedMediaProbe(artifactId, duration, textOrNull(format, "format_name"),
                variable, compatible, required, streams);
    }

    private static MediaStream stream(JsonNode raw, ArtifactId artifactId, int index) {
        String type = textOrNull(raw, "codec_type");
        StreamKind kind = mapKind(type);
        Matcher time = fraction(textOrNull(raw, "time_base"));
        if (time == null) throw new IllegalArgumentException("Missing or invalid source time base");
        TimeBase base = TimeBase.of(Long.parseLong(time.group(1)), Long.parseLong(time.group(2)));
        String nominal = textOrNull(raw, "r_frame_rate");
        Matcher rate = fraction(nominal);
        FrameRate frameRate = rate == null ? null
                : FrameRate.of(Long.parseLong(rate.group(1)), Long.parseLong(rate.group(2)));
        // Preserve the legacy video marker without synthesizing a nominal rate.
        boolean variable = kind == StreamKind.VIDEO && "0/0".equals(nominal)
                && "0/0".equals(textOrNull(raw, "avg_frame_rate"));
        var video = kind == StreamKind.VIDEO ? new SourceVideoDescription(
                raw.hasNonNull("width") ? raw.get("width").asInt() : null,
                raw.hasNonNull("height") ? raw.get("height").asInt() : null, textOrNull(raw, "pix_fmt"), null) : null;
        var audio = kind == StreamKind.AUDIO ? new SourceAudioDescription(
                sampleRate(raw), raw.hasNonNull("channels") ? raw.get("channels").asInt() : null,
                textOrNull(raw, "channel_layout"), textOrNull(raw, "sample_fmt"), null) : null;
        var color = new SourceColorDescription(textOrNull(raw, "color_primaries"), textOrNull(raw, "color_transfer"),
                textOrNull(raw, "color_space"), textOrNull(raw, "color_range"), null, null);
        return new MediaStream(MediaStreamId.of(artifactId.value() + ":s" + index), index, kind,
                textOrNull(raw, "codec_name"), base, frameRate, variable, video, audio, color, type);
    }

    private static Matcher fraction(String value) {
        if (value == null || "0/0".equals(value)) return null;
        Matcher match = RATIONAL.matcher(value.trim());
        return match.matches() ? match : null;
    }

    private static Integer sampleRate(JsonNode raw) {
        String rate = textOrNull(raw, "sample_rate");
        if (rate == null) return null;
        try {
            return Integer.valueOf(rate.trim());
        } catch (NumberFormatException unknown) {
            return null;
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static StreamKind mapKind(String codecType) {
        if (codecType == null) {
            return StreamKind.DATA;
        }
        return switch (codecType.toLowerCase(java.util.Locale.ROOT)) {
            case "video" -> StreamKind.VIDEO;
            case "audio" -> StreamKind.AUDIO;
            case "subtitle" -> StreamKind.SUBTITLE;
            default -> StreamKind.DATA;
        };
    }
}
