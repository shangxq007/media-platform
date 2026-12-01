package com.example.platform.config.render;

import com.example.platform.sandbox.LocalSandboxProcess;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded inspection of one verified video stream, independent of the render/Artifact write path. */
final class SourceFrameDecoder {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final int CAPTURE_BYTES = 4 * 1024 * 1024;
    private static final Map<String, String> ENVIRONMENT = Map.of("PATH", "/usr/bin:/bin", "LANG", "C",
            "LC_ALL", "C", "LD_LIBRARY_PATH",
            "/usr/lib/x86_64-linux-gnu/blas:/usr/lib/x86_64-linux-gnu/lapack:/usr/lib/x86_64-linux-gnu");
    private static final Pattern FRAME_PTS = Pattern.compile("\\bn:\\s*0\\s+pts:\\s*(-?\\d+)\\s+pts_time:");
    private static final String SCALE = "scale=w='max(1,round(min(480,min(iw*sar,480*dar))))'"
            + ":h='max(1,round(min(480,min(ih,480/dar))))',setsar=1";

    private SourceFrameDecoder() {}

    record Frame(String sample, String presentationTimestamp, long nativePts, String timeBase, byte[] png) {}
    record Selection(int ordinal, long pts, String timeBase, String presentationTimestamp) {}
    record Clock(Fraction origin, Fraction tick, String timeBase) {
        Fraction presentation(long pts) { return tick.multiply(Fraction.of(pts, 1)); }
        Fraction playback(long pts) { return presentation(pts).subtract(origin); }
    }

    @FunctionalInterface
    interface SourceRead<T> {
        T read(Path source) throws IOException;
    }

    static Frame decode(byte[] sourceBytes, int streamIndex, MediaTime start, MediaTime end) throws IOException {
        Fraction sample = midpoint(start, end);
        return fromBytes(sourceBytes, source -> {
            var observations = observations(source, streamIndex);
            Selection frame = select(observations, streamIndex, sample);
            return new Frame(sample.toString(), frame.presentationTimestamp(), frame.pts(), frame.timeBase(),
                    png(source, streamIndex, frame));
        });
    }

    static JsonNode observations(Path source, int streamIndex) throws IOException {
        // A stream-filtered frame probe cannot see a leading audio stream.
        var catalog = probe(source, List.of("-show_streams", "-show_entries",
                "stream=index,codec_type,time_base,start_pts:stream_disposition=attached_pic"));
        var frames = probe(source, List.of("-select_streams", Integer.toString(streamIndex), "-show_frames",
                "-show_entries", "frame=pts,duration,pkt_duration"));
        var observations = JSON.createObjectNode();
        observations.set("streams", catalog.path("streams"));
        observations.set("frames", frames.path("frames"));
        return observations;
    }

    static byte[] png(Path source, int streamIndex, Selection frame) throws IOException {
        // Map the exact absolute stream and verify the encoded frame against its native PTS.
        String filters = "settb=expr=" + frame.timeBase() + ",select=eq(n\\," + frame.ordinal() + "),showinfo," + SCALE;
        var image = decodeFrames(source, streamIndex, filters, 1, "png", "image2pipe");
        var pts = FRAME_PTS.matcher(image.stderr().utf8());
        byte[] png = image.stdout().bytes();
        if (!pts.find() || Long.parseLong(pts.group(1)) != frame.pts() || png.length < 8
                || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
            throw new IOException("Frame presentation timestamp or image unavailable");
        }
        return png;
    }

    static com.example.platform.sandbox.SandboxExecutionResult decodeFrames(
            Path source, int streamIndex, String filters, int frameCount, String codec, String format) throws IOException {
        return execute(source, List.of("ffmpeg", "-hide_banner", "-v", "info", "-nostdin", "-xerror",
                "-copyts", "-protocol_whitelist", "file,pipe", "-max_alloc", "67108864",
                "-threads", "2", "-filter_threads", "1", "-err_detect", "explode", "-i", source.toString(),
                "-map", "0:" + streamIndex, "-vf", filters, "-frames:v", Integer.toString(frameCount),
                "-fps_mode", "passthrough", "-map_metadata", "-1", "-c:v", codec, "-threads", "1",
                "-f", format, "pipe:1"));
    }

    static <T> T fromBytes(byte[] sourceBytes, SourceRead<T> read) throws IOException {
        Path workspace = Files.createTempDirectory("shot-frame-").toAbsolutePath().normalize();
        Path source = workspace.resolve("source.bin");
        try {
            Files.write(source, sourceBytes);
            return read.read(source);
        } finally {
            Files.deleteIfExists(source);
            Files.deleteIfExists(workspace.resolve(".sandbox-tmp"));
            Files.deleteIfExists(workspace.resolve(".sandbox-output"));
            Files.deleteIfExists(workspace);
        }
    }

    private static JsonNode probe(Path source, List<String> arguments) throws IOException {
        var command = new ArrayList<>(List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe",
                "-max_alloc", "67108864", "-threads", "2", "-err_detect", "explode"));
        command.addAll(arguments);
        command.addAll(List.of("-of", "json", source.toString()));
        var result = execute(source, command);
        if (!result.stderr().utf8().isBlank()) throw new IOException("Invalid frame probe");
        return JSON.readTree(result.stdout().bytes());
    }

    private static com.example.platform.sandbox.SandboxExecutionResult execute(Path source, List<String> command)
            throws IOException {
        Path dir = source.getParent();
        var result = LocalSandboxProcess.execute(command, dir, dir, Set.of(source), ENVIRONMENT,
                TIMEOUT, CAPTURE_BYTES, SandboxCancellation.never());
        if (result.failure().isPresent() || result.exitCode().orElse(-1) != 0
                || result.stdout().truncated() || result.stderr().truncated()) {
            throw new IOException("Source frame inspection unavailable");
        }
        return result;
    }

    static Fraction midpoint(MediaTime start, MediaTime end) {
        if (start == null || end == null || start.compareTo(end) >= 0) {
            throw new IllegalArgumentException("Nonempty source interval required");
        }
        return Fraction.of(start.ticks(), start.timeScale()).add(Fraction.of(end.ticks(), end.timeScale()))
                .multiply(Fraction.of(1, 2));
    }

    static Clock clock(JsonNode probe, int streamIndex) throws IOException {
        var streams = probe.path("streams");
        JsonNode selectedStream = null;
        Fraction origin = null;
        for (var stream : streams) {
            String type = stream.path("codec_type").asText();
            if ((!"video".equals(type) && !"audio".equals(type))
                    || stream.path("disposition").path("attached_pic").asInt() != 0) continue;
            var startPts = stream.path("start_pts");
            if (!startPts.isIntegralNumber() || !startPts.canConvertToLong()) {
                throw new IOException("Source playback origin unavailable");
            }
            Fraction start = nativeTick(stream).multiply(Fraction.of(startPts.longValue(), 1));
            if (origin == null || start.compareTo(origin) < 0) origin = start;
            if ("video".equals(type) && stream.path("index").asInt(-1) == streamIndex) selectedStream = stream;
        }
        if (selectedStream == null) throw new IOException("Selected video stream unavailable");
        return new Clock(origin, nativeTick(selectedStream), selectedStream.path("time_base").asText());
    }

    static Selection select(JsonNode probe, int streamIndex, Fraction sample) throws IOException {
        Clock clock = clock(probe, streamIndex);
        // Translate the zero-based source time against the earliest exact A/V
        // start, not the rounded format.start_time or the selected track alone.
        Fraction instant = sample.add(clock.origin());
        var frames = probe.path("frames");
        Long previous = null;
        int chosen = -1;
        for (int index = 0; index < frames.size(); index++) {
            var pts = frames.path(index).path("pts");
            if (!pts.isIntegralNumber() || !pts.canConvertToLong()
                    || previous != null && pts.longValue() < previous) {
                throw new IOException("Decoded presentation order unavailable");
            }
            if (clock.presentation(pts.longValue()).compareTo(instant) > 0) break;
            previous = pts.longValue();
            chosen = index;
        }
        if (chosen < 0) throw new IOException("No frame covers the requested sample");
        Fraction pts = clock.presentation(previous);
        if (chosen == frames.size() - 1) {
            // The last frame has no successor. Require its actual duration and
            // do not hold end-of-stream pixels past that exclusive boundary.
            var last = frames.path(chosen);
            long duration = last.path("duration").asLong(last.path("pkt_duration").asLong(0));
            if (duration <= 0 || instant.compareTo(pts.add(clock.presentation(duration))) >= 0) {
                throw new IOException("No frame covers the requested sample");
            }
        }
        return new Selection(chosen, previous, clock.timeBase(), pts.toString());
    }

    private static Fraction nativeTick(JsonNode stream) throws IOException {
        String timeBase = stream.path("time_base").asText();
        if (!timeBase.matches("[1-9][0-9]*/[1-9][0-9]*")) throw new IOException("Source time base unavailable");
        String[] scale = timeBase.split("/");
        return Fraction.of(Long.parseLong(scale[0]), Long.parseLong(scale[1]));
    }

    /** Signed, exact fractions for native stream ticks and the source playback origin. */
    record Fraction(BigInteger numerator, BigInteger denominator) implements Comparable<Fraction> {
        Fraction {
            BigInteger divisor = numerator.gcd(denominator);
            numerator = numerator.divide(divisor);
            denominator = denominator.divide(divisor);
        }
        static Fraction of(long n, long d) {
            return new Fraction(BigInteger.valueOf(n), BigInteger.valueOf(d));
        }
        Fraction add(Fraction other) {
            return new Fraction(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                    denominator.multiply(other.denominator));
        }
        static Fraction of(MediaTime time) {
            return of(time.ticks(), time.timeScale());
        }
        Fraction subtract(Fraction other) {
            return add(new Fraction(other.numerator.negate(), other.denominator));
        }
        Fraction multiply(Fraction other) {
            return new Fraction(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
        }
        @Override public int compareTo(Fraction other) {
            return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
        }
        @Override public String toString() {
            return numerator + "/" + denominator;
        }
    }
}
