package com.example.platform.config.render;

import com.example.platform.sandbox.LocalSandboxProcess;
import com.example.platform.sandbox.SandboxCancellation;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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

    record Frame(String sample, String presentationTimestamp, byte[] png) {}
    record Selection(int ordinal, long pts, String timeBase, String presentationTimestamp) {}

    static Frame decode(byte[] sourceBytes, int streamIndex, MediaTime start, MediaTime end) throws IOException {
        Fraction sample = midpoint(start, end);
        Path workspace = Files.createTempDirectory("shot-frame-").toAbsolutePath().normalize();
        Path source = workspace.resolve("source.bin");
        try {
            Files.write(source, sourceBytes);
            var probe = execute(source, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe",
                    "-max_alloc", "67108864", "-threads", "2", "-err_detect", "explode",
                    "-select_streams", Integer.toString(streamIndex), "-show_frames",
                    "-show_entries", "frame=pts,duration,pkt_duration:stream=index,codec_type,time_base:format=start_time",
                    "-of", "json", source.toString()));
            if (!probe.stderr().utf8().isBlank()) throw new IOException("Invalid frame probe");
            Selection frame = select(JSON.readTree(probe.stdout().bytes()), streamIndex, sample);
            // Map the exact absolute stream. Keep input PTS and verify the one encoded frame's
            // timestamp against the probe before returning its pixels and presentation time together.
            String filters = "settb=expr=" + frame.timeBase() + ",select=eq(n\\," + frame.ordinal() + "),showinfo," + SCALE;
            var image = execute(source, List.of("ffmpeg", "-hide_banner", "-v", "info", "-nostdin", "-xerror",
                    "-copyts", "-protocol_whitelist", "file,pipe", "-max_alloc", "67108864",
                    "-threads", "2", "-filter_threads", "1", "-err_detect", "explode", "-i", source.toString(),
                    "-map", "0:" + streamIndex, "-vf", filters, "-frames:v", "1", "-fps_mode", "passthrough",
                    "-map_metadata", "-1", "-c:v", "png", "-threads", "1", "-f", "image2pipe", "pipe:1"));
            var pts = FRAME_PTS.matcher(image.stderr().utf8());
            byte[] png = image.stdout().bytes();
            if (!pts.find() || Long.parseLong(pts.group(1)) != frame.pts() || png.length < 8
                    || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
                throw new IOException("Frame presentation timestamp or image unavailable");
            }
            return new Frame(sample.toString(), frame.presentationTimestamp(), png);
        } finally {
            Files.deleteIfExists(source);
            Files.deleteIfExists(workspace.resolve(".sandbox-tmp"));
            Files.deleteIfExists(workspace.resolve(".sandbox-output"));
            Files.deleteIfExists(workspace);
        }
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

    static Selection select(JsonNode probe, int streamIndex, Fraction sample) throws IOException {
        var streams = probe.path("streams");
        var stream = streams.path(0);
        String timeBase = stream.path("time_base").asText("");
        if (streams.size() != 1 || stream.path("index").asInt(-1) != streamIndex
                || !"video".equals(stream.path("codec_type").asText()) || !timeBase.matches("[1-9]\\d*/[1-9]\\d*")) {
            throw new IOException("Selected video stream unavailable");
        }
        String[] scale = timeBase.split("/");
        Fraction tick = Fraction.of(Long.parseLong(scale[0]), Long.parseLong(scale[1]));
        // The clip uses the zero-based source playback clock. In a file with a
        // nonzero container start, compare against the native PTS on that file's clock.
        String origin = probe.path("format").path("start_time").asText("0");
        Fraction instant = sample.add(Fraction.decimal(origin));
        var frames = probe.path("frames");
        Long previous = null;
        int chosen = -1;
        for (int index = 0; index < frames.size(); index++) {
            var pts = frames.path(index).path("pts");
            if (!pts.isIntegralNumber() || !pts.canConvertToLong()
                    || previous != null && pts.longValue() < previous) {
                throw new IOException("Decoded presentation order unavailable");
            }
            if (tick.multiply(Fraction.of(pts.longValue(), 1)).compareTo(instant) > 0) break;
            previous = pts.longValue();
            chosen = index;
        }
        if (chosen < 0) throw new IOException("No frame covers the requested sample");
        Fraction pts = tick.multiply(Fraction.of(previous, 1));
        if (chosen == frames.size() - 1) {
            // The last frame has no successor. Require its actual duration and
            // do not hold end-of-stream pixels past that exclusive boundary.
            var last = frames.path(chosen);
            long duration = last.path("duration").asLong(last.path("pkt_duration").asLong(0));
            if (duration <= 0 || instant.compareTo(pts.add(tick.multiply(Fraction.of(duration, 1)))) >= 0) {
                throw new IOException("No frame covers the requested sample");
            }
        }
        return new Selection(chosen, previous, timeBase, pts.toString());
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
        static Fraction decimal(String decimal) {
            // ffprobe prints start_time in AV_TIME_BASE units.
            return of(new BigDecimal(decimal).movePointRight(6).longValueExact(), 1_000_000);
        }
        Fraction add(Fraction other) {
            return new Fraction(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                    denominator.multiply(other.denominator));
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
