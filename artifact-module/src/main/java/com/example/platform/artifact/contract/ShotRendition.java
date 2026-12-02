package com.example.platform.artifact.contract;

import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.example.platform.shared.time.MediaTime;
import java.util.Objects;
import java.util.Optional;
import com.fasterxml.jackson.annotation.JsonProperty;

/** camera-shot.v1: a rectilinear pinhole camera looks along -Z with +Y up and +X right.
 * Its centre moves linearly between the two world-space millimetre positions, without rotation.
 * Source playback seconds equal shot-local seconds on [0, duration). */
public record ShotRendition(Intent intent, Pass pass) {
    public enum Pass { PREVIS, FINAL }
    public record Position(@JsonProperty(required = true) int x, @JsonProperty(required = true) int y,
                           @JsonProperty(required = true) int z) {
        String coordinates() { return x + "," + y + "," + z; }
    }
    public record Intent(String format, String shotId, Position startMm, Position endMm,
                         int horizontalFovMillidegrees, String duration) {
        public Intent {
            if (!"camera-shot.v1".equals(format) || shotId == null || !shotId.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}")
                    || horizontalFovMillidegrees < 1 || horizontalFovMillidegrees >= 180000
                    || duration == null || !duration.matches("[1-9][0-9]{0,17}/[1-9][0-9]{0,17}")) {
                throw new IllegalArgumentException("Invalid versioned camera shot");
            }
            Objects.requireNonNull(startMm, "startMm");
            Objects.requireNonNull(endMm, "endMm");
            duration = MediaTime.parse(duration).toString();
        }
    }
    public ShotRendition {
        Objects.requireNonNull(intent, "shot intent");
        Objects.requireNonNull(pass, "rendition pass");
    }

    /** Check the decoded picture spans on the common playback clock before registering this pass. */
    public Optional<String> registrationIssue(ArtifactSourceFacts source) {
        var selection = source.executableStreamIssue(ArtifactSourceFacts.Kind.VIDEO, Optional.empty());
        if (selection.isPresent()) return selection;

        var picture = source.streams().stream().filter(stream -> stream.kind() == ArtifactSourceFacts.Kind.VIDEO)
                .findFirst().orElseThrow();
        if (picture.stillImage() || picture.decodedCoverage() == null) {
            return Optional.of("Shot registration requires verified timed picture coverage on the source playback clock.");
        }
        var shotEnd = MediaTime.parse(intent.duration());
        for (var span : picture.decodedCoverage().intervals()) {
            if (span.end().isGreaterThan(shotEnd)) {
                return Optional.of("Picture interval [" + span.start() + ", " + span.end() + ") s extends outside shot [0, "
                        + shotEnd + ") s. Out-of-bounds picture [" + span.start().max(shotEnd) + ", " + span.end() + ") s.");
            }
        }
        return Optional.empty();
    }

    @JsonProperty(value = "shotVersion", access = JsonProperty.Access.READ_ONLY)
    public String shotVersion() {
        return CanonicalCommandFingerprint.builder(intent.format()).required("shotId", intent.shotId())
                .required("startMm", intent.startMm().coordinates()).required("endMm", intent.endMm().coordinates())
                .required("horizontalFovMillidegrees", Integer.toString(intent.horizontalFovMillidegrees()))
                .required("duration", intent.duration()).sha256Hex();
    }
}
