package com.example.platform.timeline.app;

import com.example.platform.artifact.app.ArtifactApplicationService.ArtifactAccessException;
import com.example.platform.artifact.app.ArtifactSourcePinAuthority;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.timeline.api.composition.TimelineSourceValidation;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Artifact-native implementation of the published {@link TimelineSourceValidation} contract
 * (TIMELINE_SOURCE_VALIDATION_ARTIFACT_PIN_V1, decision TYPED-ARTIFACT-PATH-1B-001).
 *
 * <p>Validates the binding's immutable Artifact pin — identity, tenant/project scope, content
 * digest and usable lifecycle through {@link ArtifactSourcePinAuthority}, then checks the
 * Artifact-owned normalized source duration and stream identity for the exact pin.
 *
 * <p>This bean is the default-profile authority. The retired media-backed
 * {@code TimelineSourceReferenceValidator} remains fenced behind {@code legacy-media-disabled},
 * and this implementation is disabled in that profile so exactly one implementation is active.
 *
 * <p>Resolution is scope-bound: without an explicit tenant and project the validator fails closed
 * instead of consulting ambient context or falling back to a structural-only verdict.
 */
@Component
@Profile("!legacy-media-disabled")
public class ArtifactPinTimelineSourceValidator implements TimelineSourceValidation, TimelineVideoSourceInspection {

    private static final String SCOPE_REQUIRED =
            "source artifact pin validation requires tenant and project scope";

    private final ArtifactSourcePinAuthority pins;
    private final ArtifactSourceFactsQuery sourceFacts;

    public ArtifactPinTimelineSourceValidator(ArtifactSourcePinAuthority pins,
                                              ArtifactSourceFactsQuery sourceFacts) {
        this.pins = Objects.requireNonNull(pins, "pins");
        this.sourceFacts = Objects.requireNonNull(sourceFacts, "sourceFacts");
    }

    @Override
    public ValidationResult validate(MediaStreamSourceBinding binding) {
        if (binding == null) {
            return invalid("source binding required");
        }
        // The context-free form carries no scope, and Artifact pin resolution is scope-bound.
        return invalid(SCOPE_REQUIRED);
    }

    @Override
    public ValidationResult validate(
            MediaStreamSourceBinding binding,
            String expectedTenantId,
            String expectedProjectId,
            TrackType expectedTrackType) {
        return validate(binding, expectedTenantId, expectedProjectId, expectedTrackType, false);
    }

    @Override
    public ValidationResult validateRoutedVideo(MediaStreamSourceBinding binding, String tenant, String project) {
        return validate(binding, tenant, project, TrackType.VIDEO, true);
    }

    private ValidationResult validate(MediaStreamSourceBinding binding, String expectedTenantId,
            String expectedProjectId, TrackType expectedTrackType, boolean routedEmbeddedAudio) {
        var failure = pinFailure(binding, expectedTenantId, expectedProjectId);
        return failure == null ? validateFacts(binding, expectedTenantId, expectedProjectId, expectedTrackType, routedEmbeddedAudio)
                : invalid(failure);
    }

    private String pinFailure(MediaStreamSourceBinding binding, String tenant, String project) {
        if (binding == null) return "source binding required";
        if (tenant == null || tenant.isBlank() || project == null || project.isBlank()) return SCOPE_REQUIRED;
        var resolution = pins.resolvePin(tenant, project, binding.artifactId(), binding.contentDigest());
        String pin = binding.artifactId().value() + "@" + binding.contentDigest().canonicalValue();
        return switch (resolution.outcome()) {
            case RESOLVED -> null;
            case UNKNOWN_ARTIFACT -> "source artifact pin is unknown: " + pin;
            case OUT_OF_SCOPE -> "source artifact pin is outside target project scope: " + pin;
            case NOT_USABLE -> "source artifact pin is not usable: " + pin;
            case PIN_MISMATCH -> "source artifact pin content digest mismatch: " + pin + " recorded=" + resolution.artifactDigest();
        };
    }

    @Override
    public VideoUse inspectVideoUse(MediaStreamSourceBinding binding, String tenant, String project, boolean withAudio) {
        String video = binding.mediaStreamId().value();
        var failure = pinFailure(binding, tenant, project);
        if (failure != null) return new VideoUse(video, null, List.of(), new SourceIssue("SOURCE", failure, null));
        final Optional<ArtifactSourceFacts> observation;
        try {
            observation = withAudio ? sourceFacts.findForAudioPlayback(tenant, project, binding.artifactId(), binding.contentDigest())
                    : sourceFacts.findForVideoPlayback(tenant, project, binding.artifactId(), binding.contentDigest());
        } catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException unavailable) {
            return new VideoUse(video, null, List.of(),
                    new SourceIssue("SOURCE", "Source coverage could not be verified from the pinned media.", null));
        }
        if (observation.isEmpty()) {
            return new VideoUse(video, null, List.of(), new SourceIssue("SOURCE", "Verified source facts are unavailable.", null));
        }
        var facts = observation.get();
        String audio = withAudio && facts.executableStreamIssue(ArtifactSourceFacts.Kind.AUDIO, Optional.empty()).isEmpty()
                ? facts.streams().stream().filter(s -> s.kind() == ArtifactSourceFacts.Kind.AUDIO).findFirst().orElseThrow().streamId()
                : null;
        var requested = binding.sourceRange();
        SourceIssue issue = facts.videoIssue(video, requested.start(), requested.end(), withAudio)
                .map(problem -> new SourceIssue(problem.streamKind().name(), problem.message(),
                        problem.missing() == null ? null : window(problem.missing()))).orElse(null);
        if (issue == null && requested.end().isGreaterThan(facts.duration())) {
            issue = new SourceIssue("SOURCE", "Source range exceeds accepted media duration.", null);
        }
        return new VideoUse(video, audio, facts.usableVideoIntervals(video, withAudio).stream()
                .map(ArtifactPinTimelineSourceValidator::window).toList(), issue);
    }

    private static SourceWindow window(ArtifactSourceFacts.PlaybackInterval interval) {
        return new SourceWindow(interval.start(), interval.end());
    }

    private ValidationResult validateFacts(MediaStreamSourceBinding binding, String tenant,
            String project, TrackType trackType, boolean routedEmbeddedAudio) {
        final Optional<ArtifactSourceFacts> facts;
        if (routedEmbeddedAudio) {
            try {
                facts = sourceFacts.findForAudioPlayback(tenant, project, binding.artifactId(), binding.contentDigest());
            } catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException unavailable) {
                return invalid("Source picture and audio coverage could not be verified from the pinned media.");
            }
        } else {
            facts = sourceFacts.find(tenant, project, binding.artifactId(), binding.contentDigest());
        }
        if (facts.isEmpty()) return invalid("normalized source facts unavailable for artifact pin");
        if (binding.sourceRange().end().isGreaterThan(facts.get().duration())) {
            return invalid("source range exceeds accepted media duration (short by "
                    + binding.sourceRange().end().subtract(facts.get().duration()) + " s)");
        }
        if (routedEmbeddedAudio) {
            return facts.get().routedVideoIssue(binding.mediaStreamId().value(), binding.sourceRange().start(),
                    binding.sourceRange().end()).map(issue -> invalid(issue.message())).orElseGet(
                            ArtifactPinTimelineSourceValidator::valid);
        }
        var expected = switch (trackType == null ? TrackType.TEXT : trackType) {
            case VIDEO -> ArtifactSourceFacts.Kind.VIDEO;
            case AUDIO -> ArtifactSourceFacts.Kind.AUDIO;
            default -> null;
        };
        var stream = facts.get().streams().stream().filter(item ->
                item.streamId().equals(binding.mediaStreamId().value()) && item.kind() == expected).findFirst();
        if (expected == null || stream.isEmpty()) {
            return invalid("source stream is unavailable or incompatible with target track");
        }
        // A late picture starts on the common clock, so its playable upper
        // bound can exceed its stream length. Unrouted clips do not promise A/V coverage.
        var selected = stream.get();
        var streamEnd = expected == ArtifactSourceFacts.Kind.VIDEO && selected.playbackInterval() != null
                ? selected.playbackInterval().end() : selected.duration();
        if (binding.sourceRange().end().isGreaterThan(streamEnd)) {
            return invalid("source range exceeds accepted stream duration (short by "
                    + binding.sourceRange().end().subtract(streamEnd) + " s)");
        }
        return valid();
    }

    private static ValidationResult valid() {
        return new ValidationResult(true, List.of());
    }

    private static ValidationResult invalid(String violation) {
        return new ValidationResult(false, List.of(violation));
    }
}
