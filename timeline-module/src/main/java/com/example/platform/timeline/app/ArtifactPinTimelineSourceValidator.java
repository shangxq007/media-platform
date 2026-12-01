package com.example.platform.timeline.app;

import com.example.platform.artifact.app.ArtifactApplicationService.ArtifactAccessException;
import com.example.platform.artifact.app.ArtifactSourcePinAuthority;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineSourceValidation;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import java.util.List;
import java.util.Objects;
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
public class ArtifactPinTimelineSourceValidator implements TimelineSourceValidation {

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
        if (binding == null) {
            return invalid("source binding required");
        }
        if (expectedTenantId == null
                || expectedTenantId.isBlank()
                || expectedProjectId == null
                || expectedProjectId.isBlank()) {
            return invalid(SCOPE_REQUIRED);
        }
        var resolution = pins.resolvePin(
                expectedTenantId, expectedProjectId, binding.artifactId(), binding.contentDigest());
        String pin = binding.artifactId().value() + "@" + binding.contentDigest().canonicalValue();
        return switch (resolution.outcome()) {
            case RESOLVED -> validateFacts(binding, expectedTenantId, expectedProjectId, expectedTrackType, routedEmbeddedAudio);
            case UNKNOWN_ARTIFACT ->
                    invalid("source artifact pin is unknown: " + pin);
            case OUT_OF_SCOPE ->
                    invalid("source artifact pin is outside target project scope: " + pin);
            case NOT_USABLE ->
                    invalid("source artifact pin is not usable: " + pin);
            case PIN_MISMATCH ->
                    invalid("source artifact pin content digest mismatch: " + pin
                            + " recorded=" + resolution.artifactDigest());
        };
    }

    private ValidationResult validateFacts(MediaStreamSourceBinding binding, String tenant,
            String project, TrackType trackType, boolean routedEmbeddedAudio) {
        final java.util.Optional<ArtifactSourceFacts> facts;
        if (routedEmbeddedAudio) {
            try {
                facts = sourceFacts.findForAudioPlayback(tenant, project, binding.artifactId(), binding.contentDigest());
            } catch (ArtifactAccessException | IllegalArgumentException | IllegalStateException unavailable) {
                return invalid("Source audio coverage could not be verified from the pinned media.");
            }
        } else {
            facts = sourceFacts.find(tenant, project, binding.artifactId(), binding.contentDigest());
        }
        if (facts.isEmpty()) return invalid("normalized source facts unavailable for artifact pin");
        if (binding.sourceRange().end().isGreaterThan(facts.get().duration())) {
            return invalid("source range exceeds accepted media duration (short by "
                    + binding.sourceRange().end().subtract(facts.get().duration()) + " s)");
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
        if (binding.sourceRange().end().isGreaterThan(stream.get().duration())) {
            return invalid("source range exceeds accepted stream duration (short by "
                    + binding.sourceRange().end().subtract(stream.get().duration()) + " s)");
        }
        if (routedEmbeddedAudio) {
            var audio = facts.get().streams().stream().filter(item -> item.kind() == ArtifactSourceFacts.Kind.AUDIO).toList();
            if (trackType != TrackType.VIDEO || facts.get().counts() == null || facts.get().counts().audio() != 1 || audio.size() != 1) {
                return invalid("Routed video requires one verified embedded audio stream");
            }
            var interval = audio.getFirst().playbackInterval();
            if (interval == null) return invalid("Source audio coverage could not be verified from the pinned media.");
            MediaTime from = binding.sourceRange().start(), to = binding.sourceRange().end();
            if (!interval.covers(from, to)) {
                var missing = new java.util.ArrayList<String>();
                if (from.compareTo(interval.start()) < 0) {
                    var until = to.compareTo(interval.start()) < 0 ? to : interval.start();
                    missing.add("The first " + until.subtract(from) + " s lack source audio.");
                }
                if (to.compareTo(interval.end()) > 0) {
                    var after = from.compareTo(interval.end()) > 0 ? from : interval.end();
                    missing.add("The last " + to.subtract(after) + " s lack source audio.");
                }
                missing.add("Verified source audio covers [" + interval.start() + ", " + interval.end() + ") s.");
                return invalid(String.join(" ", missing));
            }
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
