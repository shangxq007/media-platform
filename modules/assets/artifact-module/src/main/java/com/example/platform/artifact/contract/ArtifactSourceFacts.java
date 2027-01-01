package com.example.platform.artifact.contract;

import com.example.platform.shared.time.MediaTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable normalized facts bound to an accepted source Artifact. */
@org.springframework.modulith.NamedInterface("app")
public record ArtifactSourceFacts(MediaTime duration, List<Stream> streams, StreamCounts counts) {
    public ArtifactSourceFacts(MediaTime duration, List<Stream> streams) {
        this(duration, streams, null);
    }

    /** Counts all streams from the probe, including untimed streams unavailable to editing. */
    public record StreamCounts(int video, int audio) {
        public StreamCounts {
            if (video < 0 || audio < 0) throw new IllegalArgumentException("negative stream count");
        }
        public int of(Kind kind) { return kind == Kind.VIDEO ? video : audio; }
    }

    public ArtifactSourceFacts {
        Objects.requireNonNull(duration, "duration");
        if (!duration.isGreaterThan(MediaTime.ZERO)) throw new IllegalArgumentException("positive duration required");
        streams = List.copyOf(streams);
        if (counts != null) {
            for (Kind kind : Kind.values()) {
                if (streams.stream().filter(stream -> stream.kind() == kind).count() > counts.of(kind)) {
                    throw new IllegalArgumentException("source stream count contradicts timed streams");
                }
            }
        }
        if (streams.isEmpty() || streams.stream().map(Stream::streamId).distinct().count() != streams.size()) {
            throw new IllegalArgumentException("unique source streams required");
        }
        if (streams.stream().anyMatch(stream -> stream.duration().isGreaterThan(duration))) {
            throw new IllegalArgumentException("stream duration exceeds source duration");
        }
    }
    /** Attested half-open presentation span on the common, zero-based source playback clock. */
    public record PlaybackInterval(MediaTime start, MediaTime end) {
        public PlaybackInterval {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (start.compareTo(end) >= 0) throw new IllegalArgumentException("nonempty playback interval required");
        }

        public boolean covers(MediaTime from, MediaTime to) {
            return from.compareTo(to) < 0 && start.compareTo(from) <= 0 && to.compareTo(end) <= 0;
        }
    }

    /** Canonical union of decoded presentation coverage, not the stream metadata hull. */
    public record DecodedCoverage(List<PlaybackInterval> intervals) {
        public static final int MAX_INTERVALS = 4096;

        public DecodedCoverage {
            intervals = List.copyOf(intervals);
            if (intervals.isEmpty() || intervals.size() > MAX_INTERVALS) {
                throw new IllegalArgumentException("bounded nonempty decoded coverage required");
            }
            for (int i = 1; i < intervals.size(); i++) {
                if (intervals.get(i - 1).end().compareTo(intervals.get(i).start()) >= 0) {
                    throw new IllegalArgumentException("decoded coverage must be sorted, separated and merged");
                }
            }
        }

        public Optional<PlaybackInterval> firstMissing(MediaTime from, MediaTime to) {
            if (from.compareTo(to) >= 0) throw new IllegalArgumentException("nonempty source window required");
            MediaTime cursor = from;
            for (var span : intervals) {
                if (span.end().compareTo(cursor) <= 0) continue;
                if (span.start().compareTo(cursor) > 0) {
                    return Optional.of(new PlaybackInterval(cursor,
                            span.start().compareTo(to) <= 0 ? span.start() : to));
                }
                cursor = span.end();
                if (cursor.compareTo(to) >= 0) return Optional.empty();
            }
            return Optional.of(new PlaybackInterval(cursor, to));
        }
    }

    /** Current render admission requires one observed stream of this kind, even if other streams were untimed. */
    public Optional<String> executableStreamIssue(Kind kind, Optional<String> selectedId) {
        String medium = kind == Kind.VIDEO ? "video" : "audio";
        if (counts == null) return Optional.of("The source " + medium + " stream count could not be verified.");
        int count = counts.of(kind);
        if (count > 1) {
            return Optional.of("This source contains " + count + " " + medium
                    + " streams, but the current export path supports one " + medium + " stream.");
        }
        if (count == 0) return Optional.of("The source contains no " + medium + " stream for export.");
        var matches = streams.stream().filter(s -> s.kind() == kind).toList();
        if (matches.size() != 1 || selectedId.isPresent() && !matches.getFirst().streamId().equals(selectedId.get())) {
            return Optional.of("The selected " + medium + " stream could not be verified for export.");
        }
        return Optional.empty();
    }

    public record RoutedVideoIssue(RoutedVideoIssueKind kind, Kind streamKind, String message, PlaybackInterval missing) {}
    public enum RoutedVideoIssueKind { STREAM_SELECTION, COVERAGE }

    public Optional<RoutedVideoIssue> routedVideoIssue(String pictureId, MediaTime from, MediaTime to) {
        return videoIssue(pictureId, from, to, true);
    }

    /** Exact selection and coverage for a picture, with embedded audio only when required. */
    public Optional<RoutedVideoIssue> videoIssue(String pictureId, MediaTime from, MediaTime to, boolean withAudio) {
        var streamIssue = videoSelectionIssue(pictureId, withAudio);
        if (streamIssue.isPresent()) return streamIssue;
        if (from.compareTo(to) >= 0) {
            return Optional.of(new RoutedVideoIssue(RoutedVideoIssueKind.COVERAGE, Kind.VIDEO,
                    "Source picture requires a nonempty source window.", null));
        }
        return coverageIssue(selectedPicture(pictureId), from, to)
                .or(() -> withAudio ? coverageIssue(firstAudio(), from, to) : Optional.empty());
    }

    /** Whole-source maximal half-open intervals on which this particular use is verified. */
    public List<PlaybackInterval> usableVideoIntervals(String pictureId, boolean withAudio) {
        if (videoSelectionIssue(pictureId, withAudio).isPresent()) return List.of();
        var picture = coverage(selectedPicture(pictureId));
        if (picture == null) return List.of();
        var usable = new ArrayList<PlaybackInterval>();
        var spans = picture.intervals();
        if (withAudio) {
            var audio = coverage(firstAudio());
            if (audio == null) return List.of();
            var audioSpans = audio.intervals();
            int p = 0, a = 0;
            while (p < spans.size() && a < audioSpans.size()) {
                var left = spans.get(p);
                var right = audioSpans.get(a);
                appendBounded(usable, max(left.start(), right.start()), min(left.end(), right.end()));
                int compare = left.end().compareTo(right.end());
                if (compare <= 0) p++;
                if (compare >= 0) a++;
            }
        } else {
            for (var span : spans) appendBounded(usable, span.start(), span.end());
        }
        return List.copyOf(usable);
    }

    private Optional<RoutedVideoIssue> videoSelectionIssue(String pictureId, boolean withAudio) {
        var video = executableStreamIssue(Kind.VIDEO, Optional.of(pictureId))
                .map(message -> new RoutedVideoIssue(RoutedVideoIssueKind.STREAM_SELECTION, Kind.VIDEO, message, null));
        return video.or(() -> withAudio ? executableStreamIssue(Kind.AUDIO, Optional.empty())
                .map(message -> new RoutedVideoIssue(RoutedVideoIssueKind.STREAM_SELECTION, Kind.AUDIO, message, null))
                : Optional.empty());
    }

    private Stream selectedPicture(String id) {
        return streams.stream().filter(s -> s.streamId().equals(id)).findFirst().orElseThrow();
    }

    private Stream firstAudio() {
        return streams.stream().filter(s -> s.kind() == Kind.AUDIO).findFirst().orElseThrow();
    }

    private static DecodedCoverage coverage(Stream stream) {
        // A verified still has an explicit platform-defined holding interval, not decoded continuous motion.
        return stream.stillImage()
                ? new DecodedCoverage(List.of(new PlaybackInterval(MediaTime.ZERO, stream.duration())))
                : stream.decodedCoverage();
    }

    private static Optional<RoutedVideoIssue> coverageIssue(Stream stream, MediaTime from, MediaTime to) {
        String medium = stream.kind() == Kind.VIDEO ? "picture" : "audio";
        var coverage = coverage(stream);
        if (coverage == null) {
            return Optional.of(new RoutedVideoIssue(RoutedVideoIssueKind.COVERAGE, stream.kind(),
                    "Source " + medium + " coverage could not be verified from the pinned media.", null));
        }
        return coverage.firstMissing(from, to).map(gap -> {
            String missing = "Missing source " + medium + " [" + gap.start() + ", " + gap.end() + ") s.";
            if (gap.start().equals(from)) {
                missing = "The first " + gap.end().subtract(from) + " s lack source " + medium + ". " + missing;
            }
            return new RoutedVideoIssue(RoutedVideoIssueKind.COVERAGE, stream.kind(), missing, gap);
        });
    }

    private void appendBounded(List<PlaybackInterval> out, MediaTime from, MediaTime to) {
        var end = min(to, duration);
        if (from.compareTo(end) < 0) out.add(new PlaybackInterval(from, end));
    }

    private static MediaTime min(MediaTime a, MediaTime b) { return a.compareTo(b) <= 0 ? a : b; }
    private static MediaTime max(MediaTime a, MediaTime b) { return a.compareTo(b) >= 0 ? a : b; }

    /** Decoded coded-picture raster. Independent of sample aspect ratio and display rotation. */
    public record NativePictureRaster(int width, int height, Boolean uprightSquarePixels) {
        public NativePictureRaster(int width, int height) { this(width, height, null); }

        public NativePictureRaster {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid native picture raster");
        }
    }

    public record Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                         PlaybackInterval playbackInterval, DecodedCoverage decodedCoverage, Integer nativeSampleRate,
                         NativePictureRaster nativePictureRaster, SourceStreamEvidence evidence) {
        public boolean editableDisplayGeometry() {
            return stillImage || nativePictureRaster != null && Boolean.TRUE.equals(nativePictureRaster.uprightSquarePixels())
                    || evidence != null && evidence.displayWidth()!=null && evidence.displayHeight()!=null
                    && evidence.displayWidth()>=16 && evidence.displayHeight()>=16
                    && evidence.displayWidth()<=1920 && evidence.displayHeight()<=1920
                    && (long)evidence.displayWidth()*evidence.displayHeight()<=2073600;
        }
        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                      PlaybackInterval playbackInterval, DecodedCoverage decodedCoverage, Integer nativeSampleRate,
                      NativePictureRaster nativePictureRaster) {
            this(streamId,kind,duration,displayAspectRatio,stillImage,playbackInterval,decodedCoverage,
                    nativeSampleRate,nativePictureRaster,null);
        }

        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                      PlaybackInterval playbackInterval, DecodedCoverage decodedCoverage, Integer nativeSampleRate) {
            this(streamId, kind, duration, displayAspectRatio, stillImage, playbackInterval, decodedCoverage,
                    nativeSampleRate, null);
        }

        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                      PlaybackInterval playbackInterval, DecodedCoverage decodedCoverage) {
            this(streamId, kind, duration, displayAspectRatio, stillImage, playbackInterval, decodedCoverage, null);
        }
        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                      PlaybackInterval playbackInterval) {
            this(streamId, kind, duration, displayAspectRatio, stillImage, playbackInterval, null);
        }
        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage) {
            this(streamId, kind, duration, displayAspectRatio, stillImage, null);
        }

        public Stream(String streamId, Kind kind, MediaTime duration) {
            this(streamId, kind, duration, null, false);
        }

        public Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio) {
            this(streamId, kind, duration, displayAspectRatio, false);
        }

        public Stream {
            if (streamId == null || streamId.isBlank()) throw new IllegalArgumentException("stream identity required");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(duration, "duration");
            if (!duration.isGreaterThan(MediaTime.ZERO)) throw new IllegalArgumentException("positive stream duration required");
            if (nativeSampleRate != null && (kind != Kind.AUDIO || nativeSampleRate < 1 || nativeSampleRate > 768000)) {
                throw new IllegalArgumentException("Invalid native audio sample rate");
            }
            if (nativePictureRaster != null && kind != Kind.VIDEO) {
                throw new IllegalArgumentException("A native picture raster requires a video stream");
            }
            if (stillImage && (kind != Kind.VIDEO || displayAspectRatio == null)) {
                throw new IllegalArgumentException("A still-image projection requires a verified display aspect");
            }
            if (displayAspectRatio != null && (kind != Kind.VIDEO
                    || !displayAspectRatio.matches("[1-9][0-9]{0,9}:[1-9][0-9]{0,9}"))) {
                throw new IllegalArgumentException("Invalid source display aspect fact");
            }
        }
    }
    public enum Kind { VIDEO, AUDIO }
}
