package com.example.platform.render.domain.renderplan;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.timeline.semantics.effect.OpacityKeys;
import com.example.platform.audio.domain.mix.AudioMixInput;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.effect.ClipAudioFades;
import com.example.platform.timeline.semantics.effect.PositionKeys;
import com.example.platform.timeline.semantics.effect.ScaleKeys;
import com.example.platform.timeline.semantics.effect.GainKeys;
import java.util.Optional;

/**
 * Typed render dependency variants (C5). Sealed — no universal untyped bag.
 * Each edge carries exactly one variant.
 */
public sealed interface RenderDependency permits
        RenderDependency.DecodedFrames,
        RenderDependency.EffectInput,
        RenderDependency.AudioInput,
        RenderDependency.SubtitleRaster,
        RenderDependency.CompositeInput,
        RenderDependency.TimedCompositeInput,
        RenderDependency.TimedTrackInput {

    /**
     * Canonical variant key for deterministic edge ordering.
     */
    String variantKey();

    /** Consumer depends on a DECODE node's decoded media output. */
    record DecodedFrames() implements RenderDependency {
        @Override
        public String variantKey() {
            return "DECODED_FRAMES";
        }
    }

    /** Consumer depends on an EFFECT node's processed output. */
    record EffectInput() implements RenderDependency {
        @Override
        public String variantKey() {
            return "EFFECT_INPUT";
        }
    }

    /** Audio consumer depends on a clip audio source/process/mix node. */
    record AudioInput(AudioMixInput mixInput) implements RenderDependency {
        public AudioInput {
            if (mixInput == null) {
                throw new IllegalArgumentException("AudioInput mixInput required");
            }
        }

        @Override
        public String variantKey() {
            return "AUDIO_INPUT:" + mixInput;
        }
    }

    /**
     * TIMED_TEXT consumer depends on a future raster-input node (reserved;
     * unused in this slice).
     */
    record SubtitleRaster() implements RenderDependency {
        @Override
        public String variantKey() {
            return "SUBTITLE_RASTER";
        }
    }

    /**
     * ROADMAP20 correction F2: COMPOSITE/OUTPUT consumer depends on the typed
     * visual composition input (video producer and/or TIMED_TEXT raster output).
     */
    record CompositeInput() implements RenderDependency {
        @Override
        public String variantKey() {
            return "COMPOSITE_INPUT";
        }
    }

    /** A video producer's exact visible interval in the requested Timeline. */
    record TimedCompositeInput(com.example.platform.shared.time.MediaTime start,
                               com.example.platform.shared.time.MediaTime end)
            implements RenderDependency {
        public TimedCompositeInput {
            java.util.Objects.requireNonNull(start, "start");
            java.util.Objects.requireNonNull(end, "end");
            if (!start.isLessThan(end)) throw new IllegalArgumentException("positive composite interval required");
        }
        @Override public String variantKey() {
            return "TIMED_COMPOSITE_INPUT:" + start + ":" + end;
        }
    }
    /** Output-space orientation carried to a render provider for a paired wipe mask. */
    enum WipeDirection { LEFT_TO_RIGHT, RIGHT_TO_LEFT, TOP_TO_BOTTOM, BOTTOM_TO_TOP, PUSH_LEFT, PUSH_RIGHT, PUSH_UP, PUSH_DOWN }

    enum WipeCurve { LINEAR, SMOOTHSTEP }

    /** An incoming layer's authored linear transition and its explicit outgoing clip. */
    record Dissolve(String transitionId, String outgoingClipId, String incomingClipId,
                    com.example.platform.shared.time.MediaTime duration, WipeDirection wipeDirection, WipeCurve wipeCurve) {
        public Dissolve(String transitionId, String outgoingClipId, String incomingClipId,
                        MediaTime duration, WipeDirection wipeDirection) {
            this(transitionId, outgoingClipId, incomingClipId, duration, wipeDirection, WipeCurve.LINEAR);
        }
        public Dissolve(String transitionId, String outgoingClipId, String incomingClipId,
                        com.example.platform.shared.time.MediaTime duration) {
            this(transitionId, outgoingClipId, incomingClipId, duration, null);
        }

        public Dissolve {
            java.util.Objects.requireNonNull(transitionId);
            java.util.Objects.requireNonNull(outgoingClipId);
            java.util.Objects.requireNonNull(incomingClipId);
            java.util.Objects.requireNonNull(duration);
            java.util.Objects.requireNonNull(wipeCurve);
            if (wipeDirection == null && wipeCurve != WipeCurve.LINEAR) {
                throw new IllegalArgumentException("An easing curve requires a wipe");
            }
            if (transitionId.isBlank() || outgoingClipId.isBlank() || incomingClipId.isBlank()
                    || outgoingClipId.equals(incomingClipId) || duration.ticks() <= 0) {
                throw new IllegalArgumentException("Invalid dissolve identity or duration");
            }
        }
    }

    /**
     * Exact placement of a decoded media clip and its order in the verified Timeline.
     * For audio inputs the canonical AudioRoute gain/mute/balance is carried inline,
     * so the physical provider receives the authored mix values without a second
     * audio authority. Video inputs use neutral defaults.
     */
    /** Execution projection of verified opacity samples. Times use the same domain as the track placement. */
    record OpacityRamp(OpacityKeys samples) {
        public OpacityRamp { java.util.Objects.requireNonNull(samples); }
        public OpacityRamp(MediaTime firstTime, double firstValue, MediaTime lastTime, double lastValue) {
            this(new OpacityKeys(firstTime, firstValue, lastTime, lastValue));
        }
        public MediaTime firstTime() { return samples.firstTime(); }
        public MediaTime lastTime() { return samples.lastTime(); }
        public double firstValue() { return samples.firstValue(); }
        public double lastValue() { return samples.lastValue(); }
        public boolean multiKey() { return samples.keys().size() > 2; }
        public OpacityRamp relativeTo(MediaTime origin) {
            return new OpacityRamp(new OpacityKeys(samples.keys().stream()
                    .map(k -> new OpacityKeys.Key(k.time().subtract(origin), k.value())).toList()));
        }
    }

    /** Typed execution projection of a verified position animation. */
    record PositionRamp(PositionKeys keys) {
        public PositionRamp {
            if (keys.keys().isEmpty()) throw new IllegalArgumentException("Position ramp must have samples");
        }

        public PositionRamp relativeTo(com.example.platform.shared.time.MediaTime origin) {
            var samples = keys.keys().stream().map(k -> new PositionKeys.Key(
                    k.time().subtract(origin), k.xMicros(), k.yMicros(), k.easing())).toList();
            return new PositionRamp(new PositionKeys(samples));
        }

        public String canonicalSamples() {
            return keys.canonicalSamples();
        }

        public boolean endsWithin(java.math.BigDecimal durationSeconds) {
            var end = keys.keys().getLast().time();
            var seconds = java.math.BigDecimal.valueOf(end.ticks()).divide(java.math.BigDecimal.valueOf(end.timeScale()),
                    9, java.math.RoundingMode.HALF_UP);
            return seconds.compareTo(durationSeconds) <= 0;
        }

        public static PositionRamp parseSamples(String samples) {
            return new PositionRamp(PositionKeys.parseSamples(samples));
        }
    }

    /** Typed graph-side copy of the uniform scale channel. Providers do not depend on Timeline authoring. */
    record ScaleRamp(ScaleKeys keys) {
        public ScaleRamp {
            if (keys.keys().isEmpty()) throw new IllegalArgumentException("Scale ramp cannot be empty");
        }

        public ScaleRamp relativeTo(com.example.platform.shared.time.MediaTime origin) {
            return new ScaleRamp(keys.relativeTo(origin));
        }

        public String canonicalSamples() { return keys.canonicalSamples(); }

        public boolean changesScale() {
            return keys.keys().stream().anyMatch(k -> k.multiplierMicros() != 1_000_000);
        }

        public void validateRelative(com.example.platform.shared.time.MediaTime duration, int sx, int sy) {
            keys.requireInside(com.example.platform.shared.time.MediaTime.ZERO, duration);
            keys.requireBounds(sx, sy);
        }

        public static ScaleRamp parseSamples(String samples) { return new ScaleRamp(ScaleKeys.parseSamples(samples)); }
    }

    /** Graph-side projection of the audio clip multiplier, independent of route gain. */
    record GainRamp(GainKeys keys) {
        public GainRamp {
            if (keys.keys().isEmpty()) throw new IllegalArgumentException("Gain ramp cannot be empty");
        }

        public GainRamp relativeTo(com.example.platform.shared.time.MediaTime origin) {
            return new GainRamp(keys.relativeTo(origin));
        }

        public String canonicalSamples() { return keys.canonicalSamples(); }

        public void validateRelative(com.example.platform.shared.time.MediaTime duration) {
            keys.requireInside(com.example.platform.shared.time.MediaTime.ZERO, duration);
        }

        public static GainRamp parseSamples(String samples) { return new GainRamp(GainKeys.parseSamples(samples)); }
    }

    record VideoPlacement(double x, double y, double scaleX, double scaleY, double degrees,
            double left, double right, double top, double bottom, double opacity, com.example.platform.timeline.semantics.effect.VideoTransform.Pivot pivot) {}

    /** Independent authored-edge and shared-cut envelopes on a timed audio input. */
    record AudioFades(MediaTime in, MediaTime out, MediaTime crossfadeIn, MediaTime crossfadeOut) {
        public static final AudioFades NONE = new AudioFades(MediaTime.ZERO, MediaTime.ZERO);
        public static final String TIME_PATTERN = ClipAudioFades.TIME_PATTERN;

        public AudioFades(MediaTime in, MediaTime out) {
            this(in, out, MediaTime.ZERO, MediaTime.ZERO);
        }

        public AudioFades {
            new ClipAudioFades(in, out);
            new ClipAudioFades(crossfadeIn, crossfadeOut);
            if ((in.ticks() > 0 && crossfadeIn.ticks() > 0) || (out.ticks() > 0 && crossfadeOut.ticks() > 0)) {
                throw new IllegalArgumentException("Authored edge fade conflicts with a shared-cut transition");
            }
        }

        public boolean active() { return in.ticks() > 0 || out.ticks() > 0 || hasCrossfade(); }

        public boolean hasCrossfade() { return crossfadeIn.ticks() > 0 || crossfadeOut.ticks() > 0; }

        public void requireFits(MediaTime renderedDuration) {
            // Only the crossfade owns the outgoing source tail beyond the authored clip.
            MediaTime clipDuration = renderedDuration.subtract(crossfadeOut);
            new ClipAudioFades(in, out).requireFits(clipDuration);
            if (crossfadeIn.isGreaterThan(clipDuration)) {
                throw new IllegalArgumentException("Crossfade attack exceeds the authored clip duration");
            }
        }

        public static AudioFades parse(String fadeIn, String fadeOut) {
            return parse(fadeIn, fadeOut, "0", "0");
        }

        public static AudioFades parse(String fadeIn, String fadeOut, String crossfadeIn, String crossfadeOut) {
            return new AudioFades(ClipAudioFades.parseDuration(fadeIn), ClipAudioFades.parseDuration(fadeOut),
                    ClipAudioFades.parseDuration(crossfadeIn), ClipAudioFades.parseDuration(crossfadeOut));
        }
    }

    record TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                           com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                           com.example.platform.audio.domain.mix.AudioGain gain,
                           com.example.platform.audio.domain.mix.AudioMute mute,
                           com.example.platform.audio.domain.mix.StereoBalance balance,
                           com.example.platform.timeline.semantics.effect.VideoTransform transform,
                           VideoEffectSpec effect,
                           com.example.platform.shared.time.MediaTime authoredStart,
                           com.example.platform.shared.time.MediaTime authoredEnd,
                           java.util.Optional<Dissolve> dissolve, java.util.Optional<OpacityRamp> opacityKeys,
                           Optional<PositionRamp> positionKeys, Optional<ScaleRamp> scaleKeys, Optional<GainRamp> gainKeys,
                           AudioFades fades, MediaTime outgoingWipeDuration, WipeDirection outgoingWipeDirection, WipeCurve outgoingWipeCurve)
            implements RenderDependency {
        public TimedTrackInput(MediaTime start, MediaTime end, int layer, boolean audio,
                com.example.platform.audio.domain.mix.AudioGain gain,
                com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                MediaTime authoredStart, MediaTime authoredEnd, Optional<Dissolve> dissolve, Optional<OpacityRamp> opacityKeys,
                Optional<PositionRamp> positionKeys, Optional<ScaleRamp> scaleKeys, Optional<GainRamp> gainKeys, AudioFades fades) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd,
                    dissolve, opacityKeys, positionKeys, scaleKeys, gainKeys, fades, MediaTime.ZERO, WipeDirection.LEFT_TO_RIGHT, WipeCurve.LINEAR);
        }

        public TimedTrackInput(MediaTime start, MediaTime end, int layer, boolean audio,
                com.example.platform.audio.domain.mix.AudioGain gain,
                com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                MediaTime authoredStart, MediaTime authoredEnd, Optional<Dissolve> dissolve, Optional<OpacityRamp> opacityKeys,
                Optional<PositionRamp> positionKeys, Optional<ScaleRamp> scaleKeys, Optional<GainRamp> gainKeys) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd,
                    dissolve, opacityKeys, positionKeys, scaleKeys, gainKeys, AudioFades.NONE);
        }
        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                           com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                           com.example.platform.audio.domain.mix.AudioGain gain,
                           com.example.platform.audio.domain.mix.AudioMute mute,
                           com.example.platform.audio.domain.mix.StereoBalance balance,
                           com.example.platform.timeline.semantics.effect.VideoTransform transform,
                           VideoEffectSpec effect,
                           com.example.platform.shared.time.MediaTime authoredStart,
                           com.example.platform.shared.time.MediaTime authoredEnd,
                           java.util.Optional<Dissolve> dissolve) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd, dissolve, java.util.Optional.empty());
        }

        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                com.example.platform.audio.domain.mix.AudioGain gain, com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                com.example.platform.shared.time.MediaTime authoredStart, com.example.platform.shared.time.MediaTime authoredEnd,
                Optional<Dissolve> dissolve, Optional<OpacityRamp> opacityKeys) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd,
                    dissolve, opacityKeys, Optional.empty());
        }

        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                com.example.platform.audio.domain.mix.AudioGain gain, com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                com.example.platform.shared.time.MediaTime authoredStart, com.example.platform.shared.time.MediaTime authoredEnd,
                Optional<Dissolve> dissolve, Optional<OpacityRamp> opacityKeys, Optional<PositionRamp> positionKeys) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd,
                    dissolve, opacityKeys, positionKeys, Optional.empty());
        }

        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                com.example.platform.audio.domain.mix.AudioGain gain, com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                com.example.platform.shared.time.MediaTime authoredStart, com.example.platform.shared.time.MediaTime authoredEnd,
                Optional<Dissolve> dissolve, Optional<OpacityRamp> opacityKeys, Optional<PositionRamp> positionKeys,
                Optional<ScaleRamp> scaleKeys) {
            this(start, end, layer, audio, gain, mute, balance, transform, effect, authoredStart, authoredEnd,
                    dissolve, opacityKeys, positionKeys, scaleKeys, Optional.empty());
        }

        public static TimedTrackInput animatedAudio(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer,
                com.example.platform.audio.domain.mix.AudioGain gain, com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance,
                com.example.platform.shared.time.MediaTime authoredStart, com.example.platform.shared.time.MediaTime authoredEnd,
                GainRamp gainKeys) {
            return new TimedTrackInput(start, end, layer, true, gain, mute, balance,
                    com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY, VideoEffectSpec.IDENTITY,
                    authoredStart, authoredEnd, Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(), Optional.of(gainKeys));
        }

        public static TimedTrackInput envelopedAudio(MediaTime start, MediaTime end, int layer,
                com.example.platform.audio.domain.mix.AudioGain gain, com.example.platform.audio.domain.mix.AudioMute mute,
                com.example.platform.audio.domain.mix.StereoBalance balance, MediaTime authoredStart, MediaTime authoredEnd,
                Optional<GainRamp> gainKeys, AudioFades fades) {
            return new TimedTrackInput(start, end, layer, true, gain, mute, balance,
                    com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY, VideoEffectSpec.IDENTITY,
                    authoredStart, authoredEnd, Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(), gainKeys, fades);
        }

        public TimedTrackInput {
            java.util.Objects.requireNonNull(start, "start");
            java.util.Objects.requireNonNull(end, "end");
            if (gain == null) gain = com.example.platform.audio.domain.mix.AudioGain.defaultGain();
            if (mute == null) mute = com.example.platform.audio.domain.mix.AudioMute.defaultMute();
            if (balance == null) balance = com.example.platform.audio.domain.mix.StereoBalance.neutral();
            java.util.Objects.requireNonNull(transform, "transform");
            if (effect == null) effect = VideoEffectSpec.IDENTITY;
            java.util.Objects.requireNonNull(authoredStart, "authoredStart");
            java.util.Objects.requireNonNull(authoredEnd, "authoredEnd");
            java.util.Objects.requireNonNull(dissolve, "dissolve");
            if (opacityKeys.isPresent() && (opacityKeys.get().firstTime().isLessThan(authoredStart)
                    || !opacityKeys.get().lastTime().isLessThan(authoredEnd))) throw new IllegalArgumentException("Opacity ramp outside clip");
            if (effect.animation().isPresent()) {
                if (audio || opacityKeys.isPresent() || positionKeys.isPresent() || scaleKeys.isPresent()) {
                    throw new IllegalArgumentException("Conflicting picture channel projection");
                }
                effect.animation().get().requireFits(authoredEnd.subtract(authoredStart), transform);
            }
            positionKeys.ifPresent(p -> {
                if (audio) throw new IllegalArgumentException("Position keys require a video placement");
                p.keys().requireInside(authoredStart, authoredEnd);
            });
            scaleKeys.ifPresent(ramp -> {
                if (audio) throw new IllegalArgumentException("Scale channels require video");
                ramp.keys().requireInside(authoredStart, authoredEnd);
                ramp.keys().requireBounds(transform);
            });
            java.util.Objects.requireNonNull(fades, "fades");
            gainKeys.ifPresent(ramp -> {
                if (!audio) throw new IllegalArgumentException("Gain channels require audio");
                ramp.keys().requireInside(authoredStart, authoredEnd.subtract(fades.crossfadeOut()));
            });
            if (fades.active()) {
                if (!audio) throw new IllegalArgumentException("Audio fades require audio");
                fades.requireFits(authoredEnd.subtract(authoredStart));
            }
            if (audio && opacityKeys.isPresent()) throw new IllegalArgumentException("Audio cannot carry opacity keys");
            if (!start.isLessThan(end) || start.isLessThan(authoredStart) || end.isGreaterThan(authoredEnd)
                    || layer < 0 || (audio && dissolve.isPresent())) {
                throw new IllegalArgumentException("Invalid track placement or dissolve");
            }
            java.util.Objects.requireNonNull(outgoingWipeDuration, "outgoingWipeDuration");
            java.util.Objects.requireNonNull(outgoingWipeDirection, "outgoingWipeDirection");
            java.util.Objects.requireNonNull(outgoingWipeCurve, "outgoingWipeCurve");
            if (outgoingWipeDuration.ticks() == 0 && (outgoingWipeDirection != WipeDirection.LEFT_TO_RIGHT
                    || outgoingWipeCurve != WipeCurve.LINEAR)) {
                throw new IllegalArgumentException("An outgoing wipe direction requires a wipe handle");
            }
            if (outgoingWipeDuration.ticks() < 0 || (outgoingWipeDuration.ticks() > 0
                    && (audio || !authoredStart.isLessThan(authoredEnd.subtract(outgoingWipeDuration))))) {
                throw new IllegalArgumentException("A wipe requires a video source handle after the authored cut");
            }
            if (dissolve.isPresent() && authoredStart.add(dissolve.get().duration())
                    .isGreaterThan(authoredEnd.subtract(outgoingWipeDuration))) {
                throw new IllegalArgumentException("Dissolve extends beyond the authored clip");
            }
        }

        public static TimedTrackInput video(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, com.example.platform.timeline.semantics.effect.VideoTransform transform,
                VideoEffectSpec effect, com.example.platform.shared.time.MediaTime authoredStart,
                com.example.platform.shared.time.MediaTime authoredEnd, java.util.Optional<Dissolve> dissolve) {
            return video(start, end, layer, transform, effect, authoredStart, authoredEnd, dissolve, java.util.Optional.empty());
        }

        public static TimedTrackInput video(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, com.example.platform.timeline.semantics.effect.VideoTransform transform,
                VideoEffectSpec effect, com.example.platform.shared.time.MediaTime authoredStart,
                com.example.platform.shared.time.MediaTime authoredEnd, java.util.Optional<Dissolve> dissolve, java.util.Optional<OpacityRamp> opacityKeys) {
            return video(start, end, layer, transform, effect, authoredStart, authoredEnd, dissolve, opacityKeys, Optional.empty());
        }

        public static TimedTrackInput video(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, com.example.platform.timeline.semantics.effect.VideoTransform transform,
                VideoEffectSpec effect, com.example.platform.shared.time.MediaTime authoredStart,
                com.example.platform.shared.time.MediaTime authoredEnd, Optional<Dissolve> dissolve,
                Optional<OpacityRamp> opacityKeys, Optional<PositionRamp> positionKeys) {
            return video(start, end, layer, transform, effect, authoredStart, authoredEnd, dissolve, opacityKeys, positionKeys, Optional.empty());
        }

        public static TimedTrackInput video(com.example.platform.shared.time.MediaTime start,
                com.example.platform.shared.time.MediaTime end, int layer, com.example.platform.timeline.semantics.effect.VideoTransform transform,
                VideoEffectSpec effect, com.example.platform.shared.time.MediaTime authoredStart,
                com.example.platform.shared.time.MediaTime authoredEnd, Optional<Dissolve> dissolve,
                Optional<OpacityRamp> opacityKeys, Optional<PositionRamp> positionKeys, Optional<ScaleRamp> scaleKeys) {
            return video(start, end, layer, transform, effect, authoredStart, authoredEnd, dissolve,
                    opacityKeys, positionKeys, scaleKeys, MediaTime.ZERO, WipeDirection.LEFT_TO_RIGHT, WipeCurve.LINEAR);
        }

        public static TimedTrackInput video(MediaTime start, MediaTime end, int layer,
                com.example.platform.timeline.semantics.effect.VideoTransform transform, VideoEffectSpec effect,
                MediaTime authoredStart, MediaTime authoredEnd, Optional<Dissolve> dissolve,
                Optional<OpacityRamp> opacityKeys, Optional<PositionRamp> positionKeys, Optional<ScaleRamp> scaleKeys,
                MediaTime outgoingWipeDuration, WipeDirection outgoingWipeDirection, WipeCurve outgoingWipeCurve) {
            return new TimedTrackInput(start, end, layer, false,
                    com.example.platform.audio.domain.mix.AudioGain.defaultGain(),
                    com.example.platform.audio.domain.mix.AudioMute.defaultMute(),
                    com.example.platform.audio.domain.mix.StereoBalance.neutral(),
                    transform, effect, authoredStart, authoredEnd, dissolve, opacityKeys, positionKeys, scaleKeys,
                    Optional.empty(), AudioFades.NONE, outgoingWipeDuration, outgoingWipeDirection, outgoingWipeCurve);
        }

        public VideoPlacement placement() {
            double unit = com.example.platform.timeline.semantics.effect.VideoTransform.UNIT;
            return new VideoPlacement(transform.positionXMicros() / unit, transform.positionYMicros() / unit,
                    transform.scaleXMicros() / unit, transform.scaleYMicros() / unit,
                    transform.rotationMicroDegrees() / unit, transform.cropLeftMicros() / unit,
                    transform.cropRightMicros() / unit, transform.cropTopMicros() / unit,
                    transform.cropBottomMicros() / unit, transform.opacityMicros() / unit, transform.pivot());
        }

        /** Compatibility constructor: neutral mix values and identity transform. */
        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                               com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                               com.example.platform.audio.domain.mix.AudioGain gain,
                               com.example.platform.audio.domain.mix.AudioMute mute,
                               com.example.platform.audio.domain.mix.StereoBalance balance) {
            this(start, end, layer, audio, gain, mute, balance, com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY);
        }

        /** Compatibility constructor: identity effect/transition with explicit transform. */
        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                               com.example.platform.shared.time.MediaTime end, int layer, boolean audio,
                               com.example.platform.audio.domain.mix.AudioGain gain,
                               com.example.platform.audio.domain.mix.AudioMute mute,
                               com.example.platform.audio.domain.mix.StereoBalance balance,
                               com.example.platform.timeline.semantics.effect.VideoTransform transform) {
            this(start, end, layer, audio, gain, mute, balance, transform,
                    VideoEffectSpec.IDENTITY, start, end, java.util.Optional.empty());
        }

        /** Compatibility constructor: neutral mix values. */
        public TimedTrackInput(com.example.platform.shared.time.MediaTime start,
                               com.example.platform.shared.time.MediaTime end, int layer, boolean audio) {
            this(start, end, layer, audio,
                    com.example.platform.audio.domain.mix.AudioGain.defaultGain(),
                    com.example.platform.audio.domain.mix.AudioMute.defaultMute(),
                    com.example.platform.audio.domain.mix.StereoBalance.neutral(),
                    com.example.platform.timeline.semantics.effect.VideoTransform.IDENTITY, VideoEffectSpec.IDENTITY, start, end, java.util.Optional.empty());
        }

        public double gainLinear() { return gain.linear(); }
        public boolean muted() { return mute.muted(); }
        public double balanceValue() { return balance.value(); }

        @Override public String variantKey() {
            var t = transform;
            return "TIMED_TRACK_INPUT:" + start + ":" + end + ":" + layer + ":" + audio
                    + ":" + gainLinear() + ":" + muted() + ":" + balanceValue()
                    + ":" + t.positionXMicros() + ":" + t.positionYMicros() + ":" + t.scaleXMicros() + ":" + t.scaleYMicros()
                    + ":" + t.rotationMicroDegrees() + ":" + t.cropLeftMicros() + ":" + t.cropRightMicros()
                    + ":" + t.cropTopMicros() + ":" + t.cropBottomMicros() + ":" + t.opacityMicros() + t.identitySuffix()
                    + ":" + effect.brightness() + ":" + effect.contrast() + ":" + effect.saturation()
                    + ":" + effect.grayscale() + ":" + effect.fadeInSeconds() + ":"
                    + effect.fadeOutSeconds() + ":" + effect.enabled()
                    + (effect.layer().equals(PictureLayer.NORMAL) ? "" : ":picture-layer-v1:" + effect.layer().samples())
                    + effect.animation().map(a -> ":picture-channels-v1:" + a.samples()).orElse("")
                    + effect.mask().map(m -> ":source-mask:" + m.samples()).orElse("")
                    + ":" + authoredStart + ":" + authoredEnd
                    + dissolve.map(d -> ":" + d.transitionId().length() + ":" + d.transitionId()
                            + ":" + d.outgoingClipId().length() + ":" + d.outgoingClipId()
                            + ":" + d.incomingClipId().length() + ":" + d.incomingClipId()
                            + ":" + d.duration() + (d.wipeDirection() == null ? "" : ":" + d.wipeDirection())
                            + (d.wipeCurve() == WipeCurve.LINEAR ? "" : ":curve:" + d.wipeCurve())).orElse("")
                    + (outgoingWipeDuration.ticks() > 0 ? ":outgoing-wipe:" + outgoingWipeDuration + ":" + outgoingWipeDirection
                            + (outgoingWipeCurve == WipeCurve.LINEAR ? "" : ":curve:" + outgoingWipeCurve) : "")
                    + opacityKeys.map(k -> k.multiKey() ? ":opacity-curve:" + k.samples().canonicalSamples() : ":opacity:" + k.firstTime() + ":" + k.firstValue() + ":" + k.lastTime() + ":" + k.lastValue()).orElse("")
                    + positionKeys.map(p -> ":position:" + p.canonicalSamples()).orElse("")
                    + scaleKeys.map(k -> ":scale:" + k.canonicalSamples()).orElse("")
                    + (fades.hasCrossfade() ? ":audio-crossfade:" + fades.in() + ":" + fades.out()
                            + ":" + fades.crossfadeIn() + ":" + fades.crossfadeOut() : "");
        }
    }
}
