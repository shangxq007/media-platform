package com.example.platform.config.render;

import com.example.platform.config.render.ShotRepresentativeFrames.Pin;
import com.example.platform.config.render.ShotRepresentativeFrames.Source;
import com.example.platform.config.render.SourceFrameDecoder.Clock;
import com.example.platform.config.media.SourcePlaybackClock.Fraction;
import com.example.platform.config.render.SourceFrameDecoder.Selection;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Read-only proposals. Applies and conflicts remain entirely in the existing split operation. */
@Service
public class SourceCutCandidates {
    static final int WIDTH = 32;
    static final int HEIGHT = 18;
    static final int PIXELS = WIDTH * HEIGHT;
    static final int MIN_DIFFERENCE = 40 * PIXELS;
    static final int MAX_FRAMES = 4096;
    static final int MAX_RESULTS = 8;
    private static final Pattern DECODED_PTS = Pattern.compile("\\bn:\\s*(\\d+)\\s+pts:\\s*(-?\\d+)\\s+pts_time:");
    private final ShotRepresentativeFrames frames;

    public SourceCutCandidates(ShotRepresentativeFrames frames) {
        this.frames = frames;
    }

    public enum Failure { UNSUPPORTED_CLIP_MAPPING, FRAME_LIMIT, CUT_BOUNDARY_UNAVAILABLE, NO_VISIBLE_VIDEO_FRAMES }
    public static final class Unavailable extends RuntimeException {
        public final Failure failure;
        private Unavailable(Failure failure) { this.failure = failure; }
    }

    public record Evidence(Pin pin, String mediaAssetId, String artifactId, String sourceDigest, String streamId,
                           String sourceStart, String sourceEnd, String playbackOrigin, String timeBase) {}
    public record Candidate(String boundaryPts, String splitTimelineTime, int differenceSum) {}
    public record Scan(Evidence evidence, List<Candidate> candidates) {}
    public record Image(String nativePts, String presentationTimestamp, byte[] png) {}
    public record Pair(Evidence evidence, String boundaryPts, String splitTimelineTime, Image before, Image after,
                       String earlierBoundaryPts, String laterBoundaryPts) {}

    record Window(Clock clock, int firstOrdinal, List<Long> pts) {
        Selection selection(int offset) {
            long value = pts.get(offset);
            return new Selection(firstOrdinal + offset, value, clock.timeBase(), clock.presentation(value).toString());
        }
    }

    public Scan scan(String tenant, Pin pin) {
        return frames.inspect(tenant, pin, (media, bytes) -> SourceFrameDecoder.fromBytes(bytes, source -> {
            var mapping = mapping(media);
            var window = window(source, media);
            var candidates = new ArrayList<Candidate>();
            if (window.pts().size() > 1) {
                byte[] pixels = grayscale(source, media.streamIndex(), window);
                for (int right = 1; right < window.pts().size(); right++) {
                    int score = difference(pixels, right);
                    if (score >= MIN_DIFFERENCE) {
                        long pts = window.pts().get(right);
                        candidates.add(new Candidate(Long.toString(pts), split(media, mapping, window.clock(), pts), score));
                    }
                }
                candidates.sort(Comparator.comparingInt(Candidate::differenceSum).reversed()
                        .thenComparing(row -> MediaTime.parse(row.splitTimelineTime())));
            }
            return new Scan(evidence(media, window), candidates.stream().limit(MAX_RESULTS).toList());
        }));
    }

    public record Change(String nativePts, String sourceTime, int differenceSum) {}
    public record SourceScan(String artifactId, String contentDigest, String streamId, String start, String end,
                             String analyzer, String timeBase, String commonOrigin, int sampledFrames, List<Change> changes) {}

    public SourceScan scanOriginal(String tenant, String project, String artifact, String digest, String stream,
                                   int streamIndex, MediaTime start, MediaTime end) {
        return frames.inspectOriginal(tenant, project, new com.example.platform.shared.identity.ArtifactId(artifact),
                com.example.platform.shared.digest.ContentDigest.sha256(digest), bytes -> SourceFrameDecoder.fromBytes(bytes, source -> {
            var window = selectWindow(SourceFrameDecoder.observations(source,streamIndex),streamIndex,start,end);
            var changes = new ArrayList<Change>();
            if (window.pts().size() > 1) {
                byte[] pixels = grayscale(source,streamIndex,window);
                for (int i=1; i<window.pts().size(); i++) {
                    int score = difference(pixels,i);
                    if (score >= MIN_DIFFERENCE) {
                        long pts = window.pts().get(i);
                        changes.add(new Change(Long.toString(pts),window.clock().playback(pts).toString(),score));
                    }
                }
            }
            return new SourceScan(artifact,digest,stream,start.toString(),end.toString(),"grayscale-difference.32x18.v1",
                    window.clock().timeBase(),window.clock().origin().toString(),window.pts().size(),List.copyOf(changes));
        }));
    }

    public Pair pair(String tenant, Pin pin, long boundaryPts) {
        return frames.inspect(tenant, pin, (media, bytes) -> SourceFrameDecoder.fromBytes(bytes, source -> {
            var mapping = mapping(media);
            var window = window(source, media);
            int right = Collections.binarySearch(window.pts(), boundaryPts);
            if (right < 1) throw new Unavailable(Failure.CUT_BOUNDARY_UNAVAILABLE);
            boolean reversed = mapping.direction() == PlaybackDirection.REVERSE;
            int step = reversed ? -1 : 1;
            return new Pair(evidence(media, window), Long.toString(boundaryPts),
                    split(media, mapping, window.clock(), boundaryPts),
                    image(source, media, window.selection(reversed ? right : right - 1)),
                    image(source, media, window.selection(reversed ? right - 1 : right)),
                    neighbor(window, right - step), neighbor(window, right + step));
        }));
    }

    private static ConstantRateTemporalMapping mapping(Source source) {
        if (source.clip().getTemporalMapping() instanceof ConstantRateTemporalMapping mapping) return mapping;
        throw new Unavailable(Failure.UNSUPPORTED_CLIP_MAPPING);
    }

    private static String split(Source media, ConstantRateTemporalMapping mapping, Clock clock, long pts) {
        var clip = media.clip();
        var split = splitTime(clip.getStartTime(), mapping, clip.getTrimStart(), clip.getTrimEnd(), clock.playback(pts));
        // The existing Operation wire contract represents exact MediaTime as signed longs.
        MediaTime.ofTicks(split.numerator().longValueExact(), split.denominator().longValueExact());
        return split.toString();
    }

    // Invert the existing split operation's source mapping exactly. In reverse, the
    // upper bound of the right clip is exclusive, so the lower-PTS frame belongs to it.
    static Fraction splitTime(MediaTime timelineStart, ConstantRateTemporalMapping mapping,
                              MediaTime sourceStart, MediaTime sourceEnd, Fraction boundary) {
        Fraction sourceOffset = mapping.direction() == PlaybackDirection.FORWARD
                ? boundary.subtract(Fraction.of(sourceStart)) : Fraction.of(sourceEnd).subtract(boundary);
        return Fraction.of(timelineStart)
                .add(sourceOffset.multiply(Fraction.of(mapping.rate().denominator(), mapping.rate().numerator())));
    }

    private static Evidence evidence(Source source, Window window) {
        var clip = source.clip();
        return new Evidence(source.pin(), clip.getMediaAssetId(), source.artifact().value(), source.digest().canonicalValue(),
                source.streamId(), Fraction.of(clip.getTrimStart()).toString(), Fraction.of(clip.getTrimEnd()).toString(),
                window.clock().origin().toString(), window.clock().timeBase());
    }

    private static String neighbor(Window window, int index) {
        return index >= 1 && index < window.pts().size() ? Long.toString(window.pts().get(index)) : null;
    }

    private static Image image(Path source, Source media, Selection frame) throws IOException {
        return new Image(Long.toString(frame.pts()), frame.presentationTimestamp(),
                SourceFrameDecoder.png(source, media.streamIndex(), frame));
    }

    private static Window window(Path source, Source media) throws IOException {
        var probe = SourceFrameDecoder.observations(source, media.streamIndex());
        return selectWindow(probe, media.streamIndex(), media.clip().getTrimStart(), media.clip().getTrimEnd());
    }

    static Window selectWindow(JsonNode probe, int stream, MediaTime start, MediaTime end) throws IOException {
        var clock = SourceFrameDecoder.clock(probe, stream);
        Fraction from = Fraction.of(start);
        Fraction to = Fraction.of(end);
        if (from.compareTo(to) >= 0) throw new IOException("Empty source interval");
        var used = new ArrayList<Long>();
        Long previous = null;
        int first = 0;
        var presentation = probe.path("frames");
        for (int ordinal = 0; ordinal < presentation.size(); ordinal++) {
            var value = presentation.get(ordinal).path("pts");
            if (!value.isIntegralNumber() || !value.canConvertToLong()
                    || (previous != null && value.longValue() <= previous)) {
                throw new IOException("Unambiguous source presentation order unavailable");
            }
            long pts = value.longValue();
            var playback = clock.playback(pts);
            if (playback.compareTo(to) >= 0) break;
            if (playback.compareTo(from) <= 0) {
                // A nonterminal frame holds until its successor. The terminal frame
                // instead ends at its own exclusive native-duration boundary.
                first = ordinal;
                used.clear();
                if (ordinal == presentation.size() - 1 && playback.compareTo(from) < 0) {
                    var last = presentation.get(ordinal);
                    long duration = last.path("duration").asLong(last.path("pkt_duration").asLong(0));
                    if (duration <= 0) throw new IOException("Terminal video frame duration unavailable");
                    if (playback.add(clock.presentation(duration)).compareTo(from) <= 0) break;
                }
            } else if (used.size() == MAX_FRAMES) {
                throw new Unavailable(Failure.FRAME_LIMIT);
            }
            used.add(pts);
            previous = pts;
        }
        if (used.isEmpty()) throw new Unavailable(Failure.NO_VISIBLE_VIDEO_FRAMES);
        return new Window(clock, first, List.copyOf(used));
    }

    private static byte[] grayscale(Path source, int streamIndex, Window window) throws IOException {
        int count = window.pts().size();
        String filter = "settb=expr=" + window.clock().timeBase() + ",select=between(n\\," + window.firstOrdinal()
                + "\\," + (window.firstOrdinal() + count - 1) + "),showinfo=checksum=0,scale=" + WIDTH + ":" + HEIGHT
                + ":flags=area,format=gray";
        var result = SourceFrameDecoder.decodeFrames(source, streamIndex, filter, count, "rawvideo", "rawvideo");
        byte[] pixels = result.stdout().bytes();
        var markers = DECODED_PTS.matcher(result.stderr().utf8());
        for (int row = 0; row < count; row++) {
            if (!markers.find() || Integer.parseInt(markers.group(1)) != row
                    || Long.parseLong(markers.group(2)) != window.pts().get(row)) {
                throw new IOException("Decoded frames do not match the native presentation catalog");
            }
        }
        if (markers.find() || pixels.length != count * PIXELS) throw new IOException("Incomplete source samples");
        return pixels;
    }

    static int difference(byte[] pixels, int right) {
        int start = (right - 1) * PIXELS;
        int sum = 0;
        for (int offset = start; offset < start + PIXELS; offset++) {
            sum += Math.abs(Byte.toUnsignedInt(pixels[offset + PIXELS]) - Byte.toUnsignedInt(pixels[offset]));
        }
        return sum;
    }
}
