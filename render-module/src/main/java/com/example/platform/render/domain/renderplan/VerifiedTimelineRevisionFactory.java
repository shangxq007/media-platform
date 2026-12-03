package com.example.platform.render.domain.renderplan;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.timeline.semantics.effect.PictureAnimation;
import com.example.platform.timeline.semantics.effect.SourceEdgeMask;

import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.timeline.semantics.effect.ClipAudioFades;
import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineValidation;
import com.example.platform.timeline.canonical.TextElement;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.effect.BasicVideoEffect;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.clip.TimelineSourceBinding;
import com.example.platform.timeline.version.TimelineRevision;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * ROADMAP20 correction R2 B1: authoritative hydration boundary that produces a
 * {@link VerifiedTimelineRevision}.
 *
 * <p>This is the ONLY public construction path for the verified projection. It:
 * <ol>
 *   <li>loads the authoritative {@link TimelineRevision} (caller-supplied; this
 *       factory does NOT query repositories itself),</li>
 *   <li>computes the canonical content digest of the revision's
 *       {@code canonicalTimeline} using {@link TimelineContentDigester} (the
 *       timeline-module canonical digest authority),</li>
 *   <li>FAILS CLOSED on digest mismatch — a caller cannot bind revision identity
 *       R1 to fragments from R2/R3 because the projection is extracted from the
 *       SAME verified document, and the digest must match,</li>
 *   <li>extracts the typed semantic projection (clips, audio mix, text
 *       elements) from that same document,</li>
 *   <li>constructs the immutable {@link VerifiedTimelineRevision}.</li>
 * </ol>
 *
 * <p>Trust boundary: cryptographic revalidation of revision content against
 * persisted state happens here / at the application layer that supplies the
 * authoritative {@link TimelineRevision}. The pure render planner never queries
 * repositories and never loads mutable "latest" state.
 */
public final class VerifiedTimelineRevisionFactory {

    private VerifiedTimelineRevisionFactory() {
    }

    /**
     * Builds the verified planning projection from an authoritative
     * {@link TimelineRevision}. Fails closed on:
     * <ul>
     *   <li>missing canonicalTimeline (cannot verify),</li>
     *   <li>content digest mismatch (revision identity does not match content),</li>
     *   <li>unsupported source binding kind (fail closed, no silent default).</li>
     * </ul>
     *
     * @param timelineRevision authoritative immutable revision (with canonicalTimeline)
     * @param digester         timeline canonical content digester
     * @return verified immutable revision projection
     * @throws IllegalArgumentException if the revision cannot be verified
     */
    public static VerifiedTimelineRevision verified(
            TimelineRevision timelineRevision, TimelineContentDigester digester) {
        Objects.requireNonNull(timelineRevision, "timelineRevision");
        Objects.requireNonNull(digester, "digester");

        TimelineDocument document = timelineRevision.canonicalTimeline();
        if (document == null) {
            throw new IllegalArgumentException(
                    "Cannot verify TimelineRevision " + timelineRevision.revisionId()
                            + ": canonicalTimeline is absent (revision not hydrated)");
        }

        // 1. canonical content digest verification (fail closed on mismatch).
        // ROADMAP20 authority-integration: TimelineRevision.contentDigest is the
        // FULL revision semantic digest (timeline + Effect commitment) — the
        // TIMELINE-only digest lives in the revision semantic context and is
        // what the content digester recomputes.
        String computed = digester.digest(document);
        String recordedTimelineDigest = timelineRevision.semanticContext().timelineContentDigest();
        if (!computed.equals(recordedTimelineDigest)) {
            throw new IllegalArgumentException(
                    "TimelineRevision content digest mismatch for revision "
                            + timelineRevision.revisionId()
                            + ": computed=" + computed
                            + " recorded=" + recordedTimelineDigest);
        }

        TimelineValidation.verifyPersistedEditorialState(timelineRevision.productId(), document);
        if (document.getTransitions().stream().anyMatch(transition -> !transition.supportsVideoTransition() && !transition.supportsAudioCrossfade())) {
            throw new IllegalArgumentException("The revision contains an unsupported render transition profile");
        }

        // 2. extract typed semantic projection from the SAME verified document
        List<MediaClip> clips = extractClips(document);
        AudioMix audioMix = document.getAudioMix() != null ? document.getAudioMix() : AudioMix.EMPTY;
        List<TextElement> textElements = document.getTextElements() != null
                ? document.getTextElements() : List.of();

        // 3. construct the restricted immutable verified projection.
        // TimelineContentDigester returns a Base64 SHA-256; ContentDigest's
        // canonical form is lowercase hex — convert for the typed pin.
        TimelineRevisionReference reference = new TimelineRevisionReference(
                timelineRevision.revisionId(),
                ContentDigest.sha256(base64ToHex(recordedTimelineDigest)));
        var tracks = document.getTracks().stream()
                .map(track -> new VerifiedTimelineRevision.Track(track.trackId(), track.type())).toList();
        var opacity = new java.util.HashMap<String, com.example.platform.timeline.semantics.effect.OpacityKeys>();
        var position = new java.util.HashMap<String, com.example.platform.timeline.semantics.effect.PositionKeys>();
        var scale = new java.util.HashMap<String, com.example.platform.timeline.semantics.effect.ScaleKeys>();
        var gain = new java.util.HashMap<String, com.example.platform.timeline.semantics.effect.GainKeys>();
        var animation = new java.util.HashMap<String, PictureAnimation>();
        var projected = new java.util.HashSet<com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve>();
        for (var track : document.getTracks()) for (var clip : track.clips()) {
            if (track.type() != com.example.platform.timeline.canonical.TrackType.VIDEO) continue;
            String id = clip.getClipId().value();
            var target = clip.getEffects().stream().filter(e -> BasicVideoEffect.EFFECT_KEY.equals(e.effectKey()))
                    .map(e -> e.id()).filter(Objects::nonNull).findFirst().orElse(null);
            PictureAnimation.localProjection(document.getAutomations(), id, target, clip.getStartTime(),
                    PictureLayer.forEffects(clip.getEffects()).mask() != null).ifPresent(a -> {
                a.requireFits(clip.getEndTime().subtract(clip.getStartTime()), clip.getTransform());
                animation.put(id, a);
                document.getAutomations().stream().filter(c -> PictureAnimation.belongs(c, id, target)).forEach(projected::add);
            });
        }
        for (var curve : document.getAutomations()) {
            if (projected.contains(curve)) continue;
            if (com.example.platform.timeline.semantics.effect.GainKeys.isGain(curve)) {
                var owner = document.getTracks().stream().filter(t -> t.type() == com.example.platform.timeline.canonical.TrackType.AUDIO)
                        .flatMap(t -> t.clips().stream()).filter(c -> c.getClipId().value().equals(curve.targetEntityId())
                                && "MEDIA_STREAM".equals(c.getSourceKind()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported gain target"));
                var keys = com.example.platform.timeline.semantics.effect.GainKeys.forClip(document.getAutomations(),
                        curve.targetEntityId()).orElseThrow();
                keys.requireInside(owner.getStartTime(), owner.getEndTime());
                if (gain.put(curve.targetEntityId(), keys) != null) throw new IllegalArgumentException("Ambiguous gain curve");
                continue;
            }
            if (com.example.platform.timeline.semantics.effect.ScaleKeys.isScale(curve)) {
                var owner = document.getTracks().stream().filter(t -> t.type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                        .flatMap(t -> t.clips().stream()).filter(c -> c.getClipId().value().equals(curve.targetEntityId())
                                && "MEDIA_STREAM".equals(c.getSourceKind()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported scale target"));
                var keys = com.example.platform.timeline.semantics.effect.ScaleKeys.forClip(document.getAutomations(),
                        curve.targetEntityId()).orElseThrow();
                keys.requireInside(owner.getStartTime(), owner.getEndTime());
                keys.requireBounds(owner.getTransform());
                scale.put(curve.targetEntityId(), keys);
                continue;
            }
            if (com.example.platform.timeline.semantics.effect.PositionKeys.isPosition(curve)) {
                if (position.containsKey(curve.targetEntityId())) continue;
                var owner = document.getTracks().stream().filter(t -> t.type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                        .flatMap(t -> t.clips().stream()).filter(c -> c.getClipId().value().equals(curve.targetEntityId()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported position target"));
                var keys = com.example.platform.timeline.semantics.effect.PositionKeys.forClip(document.getAutomations(),
                        curve.targetEntityId()).orElseThrow();
                keys.requireInside(owner.getStartTime(), owner.getEndTime());
                position.put(curve.targetEntityId(), keys);
                continue;
            }
            if (!curve.parameterPath().equals("opacity")) throw new IllegalArgumentException("Unsupported render automation: " + curve.parameterPath());
            var owner = document.getTracks().stream().filter(t -> t.type() == com.example.platform.timeline.canonical.TrackType.VIDEO)
                    .flatMap(t -> t.clips().stream()).filter(c -> c.getEffects().stream().anyMatch(e ->
                            BasicVideoEffect.EFFECT_KEY.equals(e.effectKey()) && curve.targetEntityId().equals(e.id())))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported opacity target"));
            var envelope = com.example.platform.timeline.semantics.effect.OpacityKeys.from(curve);
            envelope.requireInside(owner.getStartTime(), owner.getEndTime());
            if (opacity.put(owner.getClipId().value(), envelope) != null) throw new IllegalArgumentException("Ambiguous opacity curve");
        }
        var fades = new java.util.HashMap<String, ClipAudioFades>();
        for (var track : document.getTracks()) for (var clip : track.clips()) {
            var envelope = ClipAudioFades.fromEffects(clip.getEffects());
            if (!envelope.active()) continue;
            if (track.type() != com.example.platform.timeline.canonical.TrackType.AUDIO) {
                throw new IllegalArgumentException("Audio fades require an audio track");
            }
            envelope.requireFits(clip.getEndTime().subtract(clip.getStartTime()));
            fades.put(clip.getClipId().value(), envelope);
        }
        return VerifiedTimelineRevision.create(reference, clips, tracks, audioMix, textElements,
                document.getTransitions(), opacity, position, scale, gain, animation, fades, document.getMetadata().effectiveCompositionAspectRatio());
    }

    /** Base64 SHA-256 -> lowercase hex (ContentDigest canonical form). */
    private static String base64ToHex(String base64Digest) {
        byte[] bytes = java.util.Base64.getDecoder().decode(base64Digest);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Extracts typed {@link MediaClip}s from the canonical document. Timeline
     * clips are the canonical persistence projection; {@link MediaClip} is the
     * typed semantic authority. Source range semantics come from the frozen
     * trimStart/trimEnd (SOURCE-RANGE semantics, P2-B); temporal mapping is
     * consumed as authored. Unsupported source bindings fail closed (no silent
     * default).
     */
    private static List<MediaClip> extractClips(TimelineDocument document) {
        List<MediaClip> clips = new ArrayList<>();
        for (TimelineTrack track : document.getTracks()) {
            for (TimelineClip clip : track.clips()) {
                clips.add(toMediaClip(track, clip));
            }
        }
        return List.copyOf(clips);
    }

    private static MediaClip toMediaClip(TimelineTrack track, TimelineClip clip) {
        MediaTime timelineStart = clip.getStartTime();
        MediaTime timelineEnd = clip.getEndTime();
        MediaClip.TimeRange timelineRange = new MediaClip.TimeRange(timelineStart, timelineEnd);

        // P2-B: trimStart/trimEnd ARE source-range semantics; missing is
        // distinguishable from authored zero and must fail closed.
        MediaTime sourceStart = clip.getTrimStart();
        MediaTime sourceEnd = clip.getTrimEnd();
        if (sourceStart == null || sourceEnd == null) {
            throw new IllegalArgumentException(
                    "TimelineClip " + clip.getClipId().value()
                            + " requires exact source range (trimStart/trimEnd)");
        }
        MediaClip.TimeRange sourceRange = new MediaClip.TimeRange(sourceStart, sourceEnd);

        TimelineSourceBinding binding = timelineSourceBinding(clip, sourceRange);
        if (!(binding instanceof MediaStreamSourceBinding mediaBinding)) {
            throw new IllegalArgumentException(
                    "TimelineClip " + clip.getClipId().value()
                            + " has unsupported source binding kind: "
                            + (binding == null ? "null" : binding.getClass().getSimpleName()));
        }
        return new MediaClip(
                clip.getClipId().value(),
                track.trackId(),
                timelineRange,
                sourceRange,
                clip.getTemporalMapping(),
                mediaBinding,
                clip.getTransform(),
                effectOf(clip), clip.getEffects().stream().filter(e -> SourceEdgeMask.EFFECT_KEY.equals(e.effectKey()))
                        .map(e -> SourceEdgeMask.fromParameters(e.parameters())).findFirst(), PictureLayer.forEffects(clip.getEffects()));
    }

    private static BasicVideoEffect effectOf(TimelineClip clip) {
        for (var effect : clip.getEffects()) {
            if (BasicVideoEffect.EFFECT_KEY.equals(effect.effectKey())) {
                return BasicVideoEffect.fromParameters(effect.parameters());
            }
        }
        return BasicVideoEffect.IDENTITY;
    }

    private static TimelineSourceBinding timelineSourceBinding(
            TimelineClip clip, MediaClip.TimeRange sourceRange) {
        if (clip.getSourceKind() == null
                || !"MEDIA_STREAM".equalsIgnoreCase(clip.getSourceKind())) {
            throw new IllegalArgumentException(
                    "Unsupported source kind for clip " + clip.getClipId().value()
                            + ": " + clip.getSourceKind());
        }
        if (clip.getMediaAssetId() == null || clip.getMediaAssetId().isBlank()
                || clip.getMediaStreamId() == null || clip.getMediaStreamId().isBlank()
                || clip.getArtifactId() == null || clip.getArtifactId().isBlank()
                || clip.getContentDigest() == null || clip.getContentDigest().isBlank()) {
            throw new IllegalArgumentException(
                    "Partial source binding for clip " + clip.getClipId().value()
                            + ": MEDIA_STREAM requires mediaAssetId, mediaStreamId, "
                            + "artifactId and contentDigest");
        }
        return new MediaStreamSourceBinding(
                MediaAssetId.of(clip.getMediaAssetId()),
                MediaStreamId.of(clip.getMediaStreamId()),
                new ArtifactId(clip.getArtifactId()),
                ContentDigest.sha256(clip.getContentDigest()),
                sourceRange);
    }
}
