package com.example.platform.artifact.contract;

import com.example.platform.shared.time.MediaTime;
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

    public record RoutedVideoIssue(RoutedVideoIssueKind kind, String message) {}
    public enum RoutedVideoIssueKind { STREAM_SELECTION, COVERAGE }

    /** Shared selection and exact coverage decision for routed picture and its implicit embedded audio. */
    public Optional<RoutedVideoIssue> routedVideoIssue(String pictureId, MediaTime from, MediaTime to) {
        var streamIssue = executableStreamIssue(Kind.VIDEO, Optional.of(pictureId))
                .or(() -> executableStreamIssue(Kind.AUDIO, Optional.empty()));
        if (streamIssue.isPresent()) {
            return streamIssue.map(message -> new RoutedVideoIssue(RoutedVideoIssueKind.STREAM_SELECTION, message));
        }
        if (from.compareTo(to) >= 0) {
            return Optional.of(new RoutedVideoIssue(RoutedVideoIssueKind.COVERAGE,
                    "Routed audio and picture require a nonempty source window."));
        }
        var picture = streams.stream().filter(s -> s.streamId().equals(pictureId)).findFirst().orElseThrow();
        var audio = streams.stream().filter(s -> s.kind() == Kind.AUDIO).findFirst().orElseThrow();
        return coverageIssue(picture, "picture", from, to).or(() -> coverageIssue(audio, "audio", from, to))
                .map(message -> new RoutedVideoIssue(RoutedVideoIssueKind.COVERAGE, message));
    }

    private static Optional<String> coverageIssue(Stream stream, String medium, MediaTime from, MediaTime to) {
        if (stream.decodedCoverage() == null) {
            return Optional.of("Source " + medium + " coverage could not be verified from the pinned media.");
        }
        return stream.decodedCoverage().firstMissing(from, to).map(gap -> {
            String missing = "Missing source " + medium + " [" + gap.start() + ", " + gap.end() + ") s.";
            if (gap.start().equals(from)) {
                return "The first " + gap.end().subtract(from) + " s lack source " + medium + ". " + missing;
            }
            return missing;
        });
    }

    public record Stream(String streamId, Kind kind, MediaTime duration, String displayAspectRatio, boolean stillImage,
                         PlaybackInterval playbackInterval, DecodedCoverage decodedCoverage) {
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
