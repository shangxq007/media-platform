package com.example.platform.config.artifact;

import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ArtifactSourceProbePort;
import com.example.platform.config.media.SourcePlaybackClock;
import com.example.platform.config.media.SourcePlaybackClock.Fraction;
import com.example.platform.media.domain.probe.MediaProbeNormalizer;
import com.example.platform.media.domain.stream.StreamKind;
import com.example.platform.sandbox.LocalSandboxProcess;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.time.ExactDecimalSeconds;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** The Artifact upload boundary probes verified bytes in the existing bounded local sandbox. */
@Component
public class SourceMediaSandboxProbe implements ArtifactSourceProbePort {
    // An editorial hold limit, not duration claimed by the original JPEG bytes.
    private static final MediaTime STILL_HOLD_LIMIT = MediaTime.ofTicks(60, 1);
    private final MediaProbeNormalizer normalizer = new MediaProbeNormalizer();

    @Override
    public ArtifactSourceFacts probe(ArtifactId id, Path verifiedSource, String mimeType) {
        Path workspace = null;
        Path source = null;
        try {
            workspace = Files.createTempDirectory("source-probe-").toAbsolutePath().normalize();
            source = workspace.resolve("source.bin");
            Files.copy(verifiedSource, source);
            boolean jpeg = "image/jpeg".equals(mimeType);
            var command = new java.util.ArrayList<>(List.of("ffprobe", "-v", "error", "-show_format", "-show_streams"));
            if (jpeg) command.addAll(List.of("-max_alloc", "67108864", "-count_frames", "-err_detect", "explode"));
            command.addAll(List.of("-of", "json", source.toString()));
            var result = LocalSandboxProcess.execute(List.copyOf(command), workspace, workspace,
                    Set.of(source), Map.of("PATH", "/usr/bin:/bin",
                            "LD_LIBRARY_PATH", "/usr/lib/x86_64-linux-gnu/blas:/usr/lib/x86_64-linux-gnu/lapack:/usr/lib/x86_64-linux-gnu",
                            "LANG", "C", "LC_ALL", "C"),
                    Duration.ofSeconds(15), 1024 * 1024, SandboxCancellation.never());
            var probe = verifiedOutput(result);
            if (jpeg) return stillImage(id, probe);
            var normalized = normalizer.normalizeSource(probe, id);
            if (normalized.duration() == null) throw new IllegalArgumentException("source duration unavailable");
            var rawStreams = probe.path("streams");
            Fraction origin = null;
            try {
                origin = SourcePlaybackClock.origin(rawStreams);
            } catch (java.io.IOException unknownClock) {
                // Upload can retain the other verified facts. No audio coverage is promised.
            }
            var frames = origin != null ? decodedFrames(workspace, source) : null;
            if (frames != null) System.getLogger(SourceMediaSandboxProbe.class.getName()).log(
                    System.Logger.Level.INFO, "Decoded source frame index {0} ({1} observations)", id.value(), frames.size());
            var streams = new java.util.ArrayList<ArtifactSourceFacts.Stream>();
            for (var stream : normalized.streams()) {
                if (stream.kind() != StreamKind.VIDEO && stream.kind() != StreamKind.AUDIO) continue;
                var raw = rawStreams.path(stream.streamIndex());
                if (raw.path("index").asInt(-1) != stream.streamIndex()) {
                    raw = null;
                    for (var candidate : rawStreams) {
                        if (candidate.path("index").asInt(-1) == stream.streamIndex()) { raw = candidate; break; }
                    }
                    if (raw == null) continue;
                }
                if (stream.kind()==StreamKind.AUDIO && frames!=null)
                    DecodedAudioClock.attach(workspace,source,raw,frames);
                var span = playbackInterval(raw, origin);
                if (span==null && origin!=null && frames!=null) {
                    // Containers such as WebM may omit the stream-duration field. Use decoded samples only.
                    var bound = new ArtifactSourceFacts.PlaybackInterval(MediaTime.ZERO,normalized.duration());
                    var observed=DecodedSourceCoverage.read(frames,raw,origin,bound);
                    if (observed!=null) span=new ArtifactSourceFacts.PlaybackInterval(observed.intervals().getFirst().start(),
                            observed.intervals().getLast().end());
                }
                MediaTime streamDuration = duration(raw);
                if (streamDuration==null && span!=null) streamDuration=span.end().subtract(span.start());
                if (streamDuration == null || !streamDuration.isGreaterThan(MediaTime.ZERO)) continue;
                if (streamDuration.isGreaterThan(normalized.duration())) streamDuration = normalized.duration();
                var decoded = frames == null ? null : DecodedSourceCoverage.read(frames, raw, origin, span);
                streams.add(new ArtifactSourceFacts.Stream(stream.id().value(),
                        stream.kind() == StreamKind.VIDEO ? ArtifactSourceFacts.Kind.VIDEO : ArtifactSourceFacts.Kind.AUDIO,
                        streamDuration, stream.kind() == StreamKind.VIDEO
                                ? SourceDisplayAspect.fromProbe(raw).orElse(null) : null, false, span, decoded,
                        stream.kind() == StreamKind.AUDIO && raw.path("sample_rate").asInt(0) > 0
                                ? raw.path("sample_rate").asInt() : null,
                        stream.kind() == StreamKind.VIDEO && raw.path("width").asInt() > 0 && raw.path("height").asInt() > 0
                                ? new ArtifactSourceFacts.NativePictureRaster(raw.path("width").asInt(), raw.path("height").asInt(),
                                        SourceDisplayAspect.uprightSquarePixels(raw))
                                : null, evidence(raw, origin, frames,workspace,source)));
            }
            int video = 0;
            int audio = 0;
            for (var raw : rawStreams) {
                switch (raw.path("codec_type").asText()) {
                    case "video" -> video++;
                    case "audio" -> audio++;
                    default -> { }
                }
            }
            return new ArtifactSourceFacts(normalized.duration(), streams, new ArtifactSourceFacts.StreamCounts(video, audio));
        } catch (java.io.IOException unavailable) {
            throw new IllegalStateException("source probe unavailable", unavailable);
        } finally {
            if (workspace != null) {
                try {
                    if (source != null) Files.deleteIfExists(source);
                    Files.deleteIfExists(workspace.resolve(".sandbox-tmp"));
                    Files.deleteIfExists(workspace.resolve(".sandbox-output"));
                    Files.deleteIfExists(workspace);
                } catch (java.io.IOException cleanup) {
                    throw new IllegalStateException("source probe cleanup failed", cleanup);
                }
            }
        }
    }

    private static com.example.platform.artifact.contract.SourceStreamEvidence evidence(JsonNode stream, Fraction origin, JsonNode frames,Path workspace,Path source) throws java.io.IOException {
        boolean audio = "audio".equals(stream.path("codec_type").asText());
        int index = stream.path("index").asInt();
        var samples = new java.util.ArrayList<com.example.platform.artifact.contract.SourceStreamEvidence.Sample>();
        if (frames != null) for (var frame : frames) {
            if (frame.path("stream_index").asInt(-1) != index) continue;
            var pts = frame.path("pts");
            var units = audio ? frame.path("nb_samples") : frame.has("duration") ? frame.get("duration") : frame.path("pkt_duration");
            if (!pts.isIntegralNumber() || !pts.canConvertToLong() || !units.isIntegralNumber()
                    || !units.canConvertToLong() || units.longValue() < 1 || samples.size() == 65536) {
                samples.clear(); break;
            }
            samples.add(new com.example.platform.artifact.contract.SourceStreamEvidence.Sample(pts.longValue(),units.longValue(),
                    audio && frame.path("sample_pts").isIntegralNumber() ? frame.get("sample_pts").longValue() : null,
                    audio ? null : switch (frame.path("pict_type").asText()) {
                        case "I" -> Boolean.TRUE;
                        case "P", "B" -> Boolean.FALSE;
                        default -> null;
                    }));
        }
        Integer angle = audio ? null : SourceDisplayAspect.quarterTurn(stream).orElse(null);
        Integer width = null, height = null;
        if (angle != null && SourceDisplayAspect.fromProbe(stream).isPresent()) {
            String[] sar = stream.path("sample_aspect_ratio").asText().split(":");
            var numerator = java.math.BigInteger.valueOf(stream.path("width").asLong()).multiply(new java.math.BigInteger(sar[0]));
            var denominator = new java.math.BigInteger(sar[1]);
            var rounded = numerator.add(denominator.shiftRight(1)).divide(denominator);
            if (rounded.signum() > 0 && rounded.bitLength() < 31) {
                int h = stream.path("height").asInt();
                width = angle % 180 == 0 ? rounded.intValue() : h;
                height = angle % 180 == 0 ? h : rounded.intValue();
            }
        }
        String matrix = null;
        for (var side : stream.path("side_data_list")) if (side.has("displaymatrix")) matrix = side.path("displaymatrix").asText();
        com.example.platform.artifact.contract.SourceColorSignal container=null,elementary=null;
        if (!audio && "h264".equals(stream.path("codec_name").asText())) {
            String id=stream.path("id").asText("");
            if (id.matches("0x[0-9a-fA-F]{1,8}|[0-9]{1,9}")) container=AvcColorSignals.container(source,Long.decode(id));
            elementary=AvcColorSignals.elementary(workspace,source,index);
        }
        return new com.example.platform.artifact.contract.SourceStreamEvidence("source-observation-v2",index,
                text(stream,"time_base"),stream.path("start_pts").isIntegralNumber() ? stream.get("start_pts").longValue() : null,
                origin == null ? null : origin.toString(),text(stream,"sample_aspect_ratio"),angle,matrix,width,height,
                text(stream,"color_range"),text(stream,"color_space"),text(stream,"color_primaries"),text(stream,"color_transfer"),
                text(stream,"channel_layout"),samples.isEmpty() ? null : samples,container,elementary);
    }

    private static String text(JsonNode stream, String name) {
        var field = stream.path(name);
        return field.isTextual() && !field.asText().equals("unknown") && !field.asText().equals("N/A") ? field.asText() : null;
    }

    private static JsonNode decodedFrames(Path workspace, Path source) throws java.io.IOException {
        var args = List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe", "-err_detect", "explode",
                "-max_alloc", "67108864", "-threads", "2", "-show_frames", "-show_entries",
                "frame=stream_index,pict_type,pts,nb_samples,duration,pkt_duration,sample_rate", "-of", "json", source.toString());
        var result = LocalSandboxProcess.execute(args, workspace, workspace, Set.of(source),
                    Map.of("PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C",
                            "LD_LIBRARY_PATH", "/usr/lib/x86_64-linux-gnu/blas:/usr/lib/x86_64-linux-gnu/lapack:/usr/lib/x86_64-linux-gnu"),
                    Duration.ofSeconds(15), 8 * 1024 * 1024, SandboxCancellation.never());
        return decodedFrameOutput(result);
    }

    static JsonNode decodedFrameOutput(com.example.platform.sandbox.SandboxExecutionResult result) {
        requireCleanup(result);
        try {
            if (result.failure().isPresent() || result.exitCode().orElse(-1) != 0
                    || result.stdout().truncated() || result.stderr().truncated() || !result.stderr().utf8().isBlank()) {
                return null;
            }
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(result.stdout().bytes()).path("frames");
        } catch (java.io.IOException invalid) {
            return null;
        }
    }

    // FFmpeg emits the AVC trace and audio block clock on stderr. A missing measurement
    // is optional only after the launcher confirms cleanup, including on process failure.
    static String ffmpegDiagnostics(List<String> command, Path workspace, Path source, Duration timeout,
                                    long limit) throws java.io.IOException {
        var result = LocalSandboxProcess.execute(command, workspace, workspace, Set.of(source),
                Map.of("PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C"),
                timeout, limit, SandboxCancellation.never());
        requireCleanup(result);
        if (result.failure().isPresent() || result.exitCode().orElse(-1) != 0 || result.stderr().truncated()) return null;
        return result.stderr().utf8();
    }

    private static void requireCleanup(com.example.platform.sandbox.SandboxExecutionResult result) {
        var observation = result.observation();
        if (observation == null || observation.cleanup() == null || !observation.cleanup().completed()) {
            throw new IllegalStateException("source probe cleanup unverified");
        }
    }

    static JsonNode verifiedOutput(com.example.platform.sandbox.SandboxExecutionResult result) {
        requireCleanup(result);
        // The launcher classifies all nonzero child exits as PROCESS_CRASHED.
        // Recognize FFprobe's invalid input response without hiding isolation,
        // startup, resource or cleanup failures behind a user input error.
        if (result.exitCode().orElse(-1) == 1 && !result.stderr().truncated() && !result.stdout().truncated()
                && result.failure().map(f -> f.code() == com.example.platform.sandbox.SandboxFailureCode.PROCESS_CRASHED)
                        .orElse(false)
                && result.stderr().utf8().stripTrailing().endsWith(": Invalid data found when processing input")) {
            throw new IllegalArgumentException("invalid source media");
        }
        if (result.failure().isPresent() || result.exitCode().isEmpty()) {
            throw new IllegalStateException("source probe unavailable");
        }
        if (result.exitCode().getAsInt() != 0 || result.stdout().truncated()
                || result.stderr().truncated() || !result.stderr().utf8().isBlank()) {
            throw new IllegalArgumentException("source probe failed or exceeded its limits");
        }
        try {
            var node = new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readTree(result.stdout().bytes());
            if (node == null || !node.isObject()) throw new IllegalArgumentException("missing probe output");
            return node;
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("invalid probe output", invalid);
        }
    }

    static ArtifactSourceFacts stillImage(ArtifactId id, JsonNode probe) {
        var streams = probe.path("streams");
        var frame = streams.path(0);
        int w = frame.path("width").asInt(), h = frame.path("height").asInt();
        String container = probe.path("format").path("format_name").asText();
        if (!streams.isArray() || streams.size() != 1 || !frame.path("index").isIntegralNumber()
                || !frame.path("index").canConvertToInt() || frame.path("index").intValue() != 0
                || !"video".equals(frame.path("codec_type").asText())
                || !"mjpeg".equals(frame.path("codec_name").asText())
                || !("jpeg_pipe".equals(container) || "image2".equals(container))
                || !"1".equals(frame.path("nb_read_frames").asText())
                || w < 2 || h < 2 || w > 4096 || h > 4096) {
            throw new IllegalArgumentException("JPEG must decode to one bounded video frame");
        }
        // Both consumers use encoded pixel orientation. No source bytes or hashes are rewritten.
        var aspect = new com.example.platform.timeline.canonical.CompositionAspectRatio(w, h);
        return new ArtifactSourceFacts(STILL_HOLD_LIMIT, List.of(new ArtifactSourceFacts.Stream(
                id.value() + ":s0", ArtifactSourceFacts.Kind.VIDEO, STILL_HOLD_LIMIT, aspect.toString(), true)),
                new ArtifactSourceFacts.StreamCounts(1, 0));
    }

    static ArtifactSourceFacts.PlaybackInterval playbackInterval(JsonNode stream, Fraction origin) {
        if (origin == null || !SourcePlaybackClock.timedMedia(stream)) return null;
        var ticks = stream.path("duration_ts");
        if (!ticks.isIntegralNumber() || !ticks.canConvertToLong() || ticks.longValue() <= 0) return null;
        try {
            var start = SourcePlaybackClock.start(stream).subtract(origin);
            var end = start.add(SourcePlaybackClock.tick(stream).multiply(Fraction.of(ticks.longValue(), 1)));
            return new ArtifactSourceFacts.PlaybackInterval(start.mediaTime(), end.mediaTime());
        } catch (java.io.IOException | IllegalArgumentException | ArithmeticException unknown) {
            return null;
        }
    }

    private static MediaTime duration(JsonNode stream) {
        try {
            String ticks = stream.path("duration_ts").asText("");
            String timeBase = stream.path("time_base").asText("");
            if (!ticks.isBlank() && timeBase.matches("[1-9][0-9]*/[1-9][0-9]*")) {
                String[] parts = timeBase.split("/");
                return MediaTime.ofTicks(Math.multiplyExact(Long.parseLong(ticks), Long.parseLong(parts[0])),
                        Long.parseLong(parts[1]));
            }
            String seconds = stream.path("duration").asText("");
            return seconds.isBlank() ? null : ExactDecimalSeconds.toMediaTime(seconds);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return null;
        }
    }
}
