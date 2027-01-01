package com.example.platform.timeline.canonicalmodel;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.MediaTimeJsonCodec;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.util.Map;
import java.util.Objects;

/**
 * Canonical first-class Transition relationship (TIMELINE_EFFECT_TRANSITION
 * C9/C10): typed participants, exact MediaTime duration, alignment, temporal
 * policy, authored parameters. Timeline owns relationship topology; local
 * semantics (duration/alignment/parameters) belong to this record.
 */
public record CanonicalTransition(
        String transitionId,
        String transitionDefinitionId,
        String transitionDefinitionVersion,
        String outgoingClipId,
        String incomingClipId,
        String mediaType,
        @JsonSerialize(using = MediaTimeJsonCodec.Serializer.class)
        @JsonDeserialize(using = MediaTimeJsonCodec.Deserializer.class)
        MediaTime duration,
        String alignment,
        String temporalPolicy,
        Map<String, String> parameters) {

    public static final String CROSS_DISSOLVE = "video.cross-dissolve";
    public static final String WIPE_LEFT_TO_RIGHT = "video.wipe-left-to-right";
    public static final String HORIZONTAL_WIPE = "video.horizontal-wipe";
    public static final String HORIZONTAL_WIPE_VERSION = "1.0";
    public static final String VERTICAL_WIPE = "video.vertical-wipe";
    public static final String VERTICAL_WIPE_VERSION = "1.0";
    public static final String EASING_WIPE = "video.wipe-easing";
    public static final String EASING_WIPE_VERSION = "1.0";
    public static final String HORIZONTAL_PUSH = "video.horizontal-push";
    public static final String VERTICAL_PUSH = "video.vertical-push";
    public static final String HORIZONTAL_PUSH_VERSION = "1.0";
    public static final String VERTICAL_PUSH_VERSION = "1.0";
    public static final String WIPE_VERSION = "1.0";
    public static final String AUDIO_CROSSFADE = "audio.crossfade";
    public static final String CROSS_DISSOLVE_VERSION = "1.0";
    private static final Map<String, String> LINEAR_CURVE = Map.of("curve", "LINEAR");

    public static CanonicalTransition crossDissolve(
            String id, String outgoing, String incoming, MediaTime duration) {
        return new CanonicalTransition(id, CROSS_DISSOLVE, CROSS_DISSOLVE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_INCOMING", "OVERLAP_TIMELINE", LINEAR_CURVE);
    }

    public static CanonicalTransition cutDissolve(String id, String outgoing, String incoming, MediaTime duration) {
        return new CanonicalTransition(id, CROSS_DISSOLVE, CROSS_DISSOLVE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES", LINEAR_CURVE);
    }

    public static CanonicalTransition cutWipe(String id, String outgoing, String incoming, MediaTime duration) {
        return new CanonicalTransition(id, WIPE_LEFT_TO_RIGHT, WIPE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES", LINEAR_CURVE);
    }

    public static CanonicalTransition horizontalWipe(String id, String outgoing, String incoming,
            MediaTime duration, HorizontalWipeDirection direction) {
        return new CanonicalTransition(id, HORIZONTAL_WIPE, HORIZONTAL_WIPE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES",
                Map.of("curve", "LINEAR", "direction", direction.name()));
    }

    @JsonIgnore
    public boolean isHorizontalWipe() {
        return isWipeLeftToRight() || HORIZONTAL_WIPE.equals(transitionDefinitionId);
    }

    /** Null for a non-wipe or an invalid direction. Legacy revisions have an implicit direction. */
    @JsonIgnore
    public HorizontalWipeDirection wipeDirection() {
        if (isWipeLeftToRight()) return HorizontalWipeDirection.LEFT_TO_RIGHT;
        String value = parameters.get("direction");
        if (!HORIZONTAL_WIPE.equals(transitionDefinitionId) || !HorizontalWipeDirection.wireValues().contains(value == null ? "" : value)) {
            return null;
        }
        return HorizontalWipeDirection.valueOf(value);
    }

    public static CanonicalTransition verticalWipe(String id, String outgoing, String incoming,
            MediaTime duration, VerticalWipeDirection direction) {
        return new CanonicalTransition(id, VERTICAL_WIPE, VERTICAL_WIPE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES",
                Map.of("curve", "LINEAR", "direction", direction.name()));
    }

    @JsonIgnore
    public boolean isVerticalWipe() {
        return VERTICAL_WIPE.equals(transitionDefinitionId);
    }

    public static CanonicalTransition easingWipe(String id, String outgoing, String incoming,
            MediaTime duration, WipeRevealDirection direction, WipeCurve curve) {
        return new CanonicalTransition(id, EASING_WIPE, EASING_WIPE_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES",
                Map.of("curve", curve.name(), "direction", direction.name()));
    }

    @JsonIgnore
    public boolean isEasingWipe() {
        return EASING_WIPE.equals(transitionDefinitionId);
    }

    /** The direction of any supported wipe, including the implicit N34 direction. */
    @JsonIgnore
    public WipeRevealDirection resolvedWipeDirection() {
        if (isEasingWipe()) {
            String value = parameters.get("direction");
            return value != null && WipeRevealDirection.wireValues().contains(value)
                    ? WipeRevealDirection.valueOf(value) : null;
        }
        if (isVerticalWipe()) {
            var direction = verticalWipeDirection();
            return direction == null ? null : WipeRevealDirection.valueOf(direction.name());
        }
        var direction = wipeDirection();
        return direction == null ? null : WipeRevealDirection.valueOf(direction.name());
    }

    @JsonIgnore
    public WipeCurve resolvedWipeCurve() {
        if (!isEasingWipe() && !isHorizontalPush() && !isVerticalPush()) return WipeCurve.LINEAR;
        String value = parameters.get("curve");
        return value != null && WipeCurve.wireValues().contains(value) ? WipeCurve.valueOf(value) : null;
    }

    @JsonIgnore
    public boolean isWipe() {
        return isHorizontalWipe() || isVerticalWipe() || isEasingWipe();
    }

    @JsonIgnore
    public VerticalWipeDirection verticalWipeDirection() {
        String value = parameters.get("direction");
        return isVerticalWipe() && value != null && VerticalWipeDirection.wireValues().contains(value)
                ? VerticalWipeDirection.valueOf(value) : null;
    }

    public static CanonicalTransition horizontalPush(String id, String outgoing, String incoming,
            MediaTime duration, HorizontalPushDirection direction, WipeCurve curve) {
        return new CanonicalTransition(id, HORIZONTAL_PUSH, HORIZONTAL_PUSH_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES",
                Map.of("curve", curve.name(), "direction", direction.name()));
    }

    @JsonIgnore
    public boolean isHorizontalPush() {
        return HORIZONTAL_PUSH.equals(transitionDefinitionId);
    }

    @JsonIgnore
    public HorizontalPushDirection pushDirection() {
        String value = parameters.get("direction");
        return isHorizontalPush() && value != null && HorizontalPushDirection.wireValues().contains(value)
                ? HorizontalPushDirection.valueOf(value) : null;
    }

    public static CanonicalTransition verticalPush(String id, String outgoing, String incoming,
            MediaTime duration, VerticalPushDirection direction, WipeCurve curve) {
        return new CanonicalTransition(id, VERTICAL_PUSH, VERTICAL_PUSH_VERSION,
                outgoing, incoming, "VIDEO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES",
                Map.of("curve", curve.name(), "direction", direction.name()));
    }

    @JsonIgnore
    public boolean isVerticalPush() {
        return VERTICAL_PUSH.equals(transitionDefinitionId);
    }

    @JsonIgnore
    public VerticalPushDirection verticalPushDirection() {
        String value = parameters.get("direction");
        return isVerticalPush() && value != null && VerticalPushDirection.wireValues().contains(value)
                ? VerticalPushDirection.valueOf(value) : null;
    }

    /** Wipes and pushes use both participants through the extent of the effect. */
    @JsonIgnore
    public boolean isPairedPictureTransition() {
        return isWipe() || isHorizontalPush() || isVerticalPush();
    }

    public boolean isWipeLeftToRight() {
        return WIPE_LEFT_TO_RIGHT.equals(transitionDefinitionId);
    }

    public boolean isVideoTransition() {
        return isCrossDissolve() || isPairedPictureTransition();
    }

    public boolean supportsVideoTransition() {
        if (supportsCrossDissolve()) return true;
        if (!"VIDEO".equals(mediaType) || !usesOutgoingHandle()) return false;
        if (isWipeLeftToRight()) {
            return WIPE_VERSION.equals(transitionDefinitionVersion) && LINEAR_CURVE.equals(parameters);
        }
        if (isHorizontalPush()) {
            return HORIZONTAL_PUSH_VERSION.equals(transitionDefinitionVersion) && parameters.size() == 2
                    && pushDirection() != null && resolvedWipeCurve() != null;
        }
        if (isVerticalPush()) {
            return VERTICAL_PUSH_VERSION.equals(transitionDefinitionVersion) && parameters.size() == 2
                    && verticalPushDirection() != null && resolvedWipeCurve() != null;
        }
        if (isEasingWipe()) {
            return EASING_WIPE_VERSION.equals(transitionDefinitionVersion) && parameters.size() == 2
                    && resolvedWipeDirection() != null && resolvedWipeCurve() != null;
        }
        if (parameters.size() != 2 || !"LINEAR".equals(parameters.get("curve"))) return false;
        if (isVerticalWipe()) {
            return VERTICAL_WIPE_VERSION.equals(transitionDefinitionVersion) && verticalWipeDirection() != null;
        }
        return HORIZONTAL_WIPE.equals(transitionDefinitionId) && HORIZONTAL_WIPE_VERSION.equals(transitionDefinitionVersion)
                && wipeDirection() != null;
    }

    public static CanonicalTransition audioCrossfade(String id, String outgoing, String incoming, MediaTime duration) {
        return new CanonicalTransition(id, AUDIO_CROSSFADE, "1.0",
                outgoing, incoming, "AUDIO", duration, "START_AT_CUT", "USE_SOURCE_HANDLES", LINEAR_CURVE);
    }

    @JsonIgnore
    public boolean isAudioCrossfade() {
        return AUDIO_CROSSFADE.equals(transitionDefinitionId);
    }

    public boolean supportsAudioCrossfade() {
        return isAudioCrossfade() && "1.0".equals(transitionDefinitionVersion) && "AUDIO".equals(mediaType)
                && LINEAR_CURVE.equals(parameters) && usesOutgoingHandle();
    }

    public boolean usesOutgoingHandle() {
        return (isVideoTransition() || isAudioCrossfade()) && "START_AT_CUT".equals(alignment)
                && "USE_SOURCE_HANDLES".equals(temporalPolicy);
    }

    public boolean isCrossDissolve() {
        return CROSS_DISSOLVE.equals(transitionDefinitionId);
    }

    public boolean supportsCrossDissolve() {
        return isCrossDissolve() && CROSS_DISSOLVE_VERSION.equals(transitionDefinitionVersion)
                && "VIDEO".equals(mediaType) && LINEAR_CURVE.equals(parameters)
                && (usesOutgoingHandle() || ("START_AT_INCOMING".equals(alignment) && "OVERLAP_TIMELINE".equals(temporalPolicy)));
    }

    public CanonicalTransition withDuration(MediaTime duration) {
        return new CanonicalTransition(transitionId, transitionDefinitionId, transitionDefinitionVersion,
                outgoingClipId, incomingClipId, mediaType, duration, alignment, temporalPolicy, parameters);
    }

    public CanonicalTransition {
        Objects.requireNonNull(transitionId, "transitionId");
        Objects.requireNonNull(transitionDefinitionId, "transitionDefinitionId");
        Objects.requireNonNull(outgoingClipId, "outgoingClipId");
        Objects.requireNonNull(incomingClipId, "incomingClipId");
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(alignment, "alignment");
        Objects.requireNonNull(temporalPolicy, "temporalPolicy");
        if (transitionId.isBlank()) throw new IllegalArgumentException("transitionId must not be blank");
        if (outgoingClipId.equals(incomingClipId)) {
            throw new IllegalArgumentException("outgoingClipId must differ from incomingClipId");
        }
        if (duration.isLessThanOrEqualTo(MediaTime.ZERO)) {
            throw new IllegalArgumentException("duration must be > zero");
        }
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
    }

    /** Canonical serialization key used for deterministic ordering. */
    public String canonicalKey() {
        return transitionId;
    }
}
