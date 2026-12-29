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

    /** Normalize real sandbox output with explicit stream indices, never a guessed source pin. */
    public NormalizedMediaProbe normalizeSource(JsonNode source, ArtifactId artifactId) {
        validateStreams(source, true);
        return normalize(parse(source), artifactId, false, false);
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
            return normalize(parse(source), artifactId,
                    observation.clientExportCompatible(), observation.normalizeRequired());
        } catch (java.io.IOException | IllegalArgumentException malformed) {
            return new NormalizedMediaProbe(artifactId, null, null, false,
                    observation.clientExportCompatible(), true, List.of());
        }
    }

    private NormalizedMediaProbe normalize(RawProbe parsed, ArtifactId artifactId,
                                            boolean compatible, boolean required) {
        MediaTime duration = parsed.durationSeconds;
        List<MediaStream> streams = new ArrayList<>();
        for (RawStream s : parsed.streams) {
            StreamKind kind = mapKind(s.codecType);
            FrameRate rate = s.frameRate != null ? FrameRate.of(s.frameRate[0], s.frameRate[1]) : null;
            TimeBase tb = TimeBase.of(s.timeBase[0], s.timeBase[1]);
            SourceVideoDescription video = kind == StreamKind.VIDEO
                    ? new SourceVideoDescription(s.width, s.height, s.pixelFormat, null) : null;
            SourceAudioDescription audio = kind == StreamKind.AUDIO
                    ? new SourceAudioDescription(s.sampleRate, s.channels, s.channelLayout, s.sampleFormat, null) : null;
            SourceColorDescription color = new SourceColorDescription(
                    s.colorPrimaries, s.colorTransfer, s.colorMatrix, s.colorRange, null, null);
            streams.add(new MediaStream(
                    MediaStreamId.of(artifactId.value() + ":s" + s.index),
                    s.index, kind, s.codecName, tb, rate, s.isVfr,
                    video, audio, color, s.codecType));
        }
        return new NormalizedMediaProbe(artifactId, duration, parsed.container,
                parsed.isVfr, compatible, required, streams);
    }

    private record RawProbe(String container, boolean isVfr, MediaTime durationSeconds, List<RawStream> streams) {}

    private record RawStream(int index, String codecType, String codecName, Integer width, Integer height,
                             String pixelFormat, long[] frameRate, long[] timeBase,
                             Integer sampleRate, Integer channels, String channelLayout, String sampleFormat,
                             boolean isVfr, String colorPrimaries, String colorTransfer, String colorMatrix,
                             String colorRange) {}

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private RawProbe parse(JsonNode root) {
        String container = null;
        boolean isVfr = false;
        MediaTime duration = null;
        List<RawStream> streams = new ArrayList<>();
        if (root == null || !root.isObject()) throw new IllegalArgumentException("Expected probe object");
        JsonNode fmt = root.path("format");
        if (!fmt.isMissingNode()) {
            container = textOrNull(fmt, "format_name");
            String dur = textOrNull(fmt, "duration");
            if (dur != null) {
                duration = com.example.platform.shared.time.ExactDecimalSeconds.toMediaTime(dur);
            }
        }
        JsonNode arr = root.path("streams");
        if (arr.isArray()) {
            int i = 0;
            for (JsonNode s : arr) {
                String codecType = textOrNull(s, "codec_type");
                long[] rate = null;
                String rfr = textOrNull(s, "r_frame_rate");
                if (rfr != null && !"0/0".equals(rfr)) {
                    Matcher m = RATIONAL.matcher(rfr.trim());
                    if (m.matches()) {
                        rate = new long[]{Long.parseLong(m.group(1)), Long.parseLong(m.group(2))};
                    }
                }
                long[] timeBase = null;
                String tb = textOrNull(s, "time_base");
                if (tb != null) {
                    Matcher m = RATIONAL.matcher(tb.trim());
                    if (m.matches()) {
                        timeBase = new long[]{Long.parseLong(m.group(1)), Long.parseLong(m.group(2))};
                    }
                }
                if (timeBase == null) throw new IllegalArgumentException("Missing or invalid source time base");
                Integer sampleRate = null;
                String sr = textOrNull(s, "sample_rate");
                if (sr != null) {
                    try {
                        sampleRate = Integer.parseInt(sr.trim());
                    } catch (NumberFormatException ignored) {
                        sampleRate = null;
                    }
                }
                boolean vfr = "0/0".equals(textOrNull(s, "avg_frame_rate"))
                        && "0/0".equals(textOrNull(s, "r_frame_rate"));
                streams.add(new RawStream(s.path("index").asInt(i), codecType, textOrNull(s, "codec_name"),
                        s.hasNonNull("width") ? s.get("width").asInt() : null,
                        s.hasNonNull("height") ? s.get("height").asInt() : null,
                        textOrNull(s, "pix_fmt"), rate, timeBase, sampleRate,
                        s.hasNonNull("channels") ? s.get("channels").asInt() : null,
                        textOrNull(s, "channel_layout"), textOrNull(s, "sample_fmt"),
                        vfr, textOrNull(s, "color_primaries"),
                        textOrNull(s, "color_transfer"),
                        textOrNull(s, "color_space"),
                        textOrNull(s, "color_range")));
                i++;
            }
        }
        return new RawProbe(container, isVfr, duration, streams);
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static StreamKind mapKind(String codecType) {
        if (codecType == null) {
            return StreamKind.DATA;
        }
        return switch (codecType.toLowerCase()) {
            case "video" -> StreamKind.VIDEO;
            case "audio" -> StreamKind.AUDIO;
            case "subtitle" -> StreamKind.SUBTITLE;
            default -> StreamKind.DATA;
        };
    }
}
