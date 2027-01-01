package com.example.platform.render.domain.renderplan;

import com.example.platform.timeline.semantics.effect.PictureLayer;
import com.example.platform.timeline.semantics.effect.PictureAnimation;
import java.util.Optional;

import com.example.platform.timeline.semantics.effect.SourceEdgeMask;

import com.example.platform.timeline.semantics.effect.BasicVideoEffect;
import java.util.Objects;

/** Provider-neutral physical projection of BasicVideoEffect. */
public record VideoEffectSpec(
        double brightness,
        double contrast,
        double saturation,
        boolean grayscale,
        double fadeInSeconds,
        double fadeOutSeconds,
        boolean enabled, Optional<SourceEdgeMask> mask, int blurRadiusPixels, Optional<PictureAnimation> animation, PictureLayer layer) {
    public VideoEffectSpec(double brightness, double contrast, double saturation, boolean grayscale, double fadeInSeconds,
            double fadeOutSeconds, boolean enabled, Optional<SourceEdgeMask> mask, int blurRadiusPixels, Optional<PictureAnimation> animation) {
        this(brightness, contrast, saturation, grayscale, fadeInSeconds, fadeOutSeconds, enabled, mask, blurRadiusPixels, animation, PictureLayer.NORMAL);
    }
    public VideoEffectSpec(double brightness, double contrast, double saturation, boolean grayscale,
            double fadeInSeconds, double fadeOutSeconds, boolean enabled, Optional<SourceEdgeMask> mask, int blurRadiusPixels) {
        this(brightness, contrast, saturation, grayscale, fadeInSeconds, fadeOutSeconds, enabled, mask, blurRadiusPixels, Optional.empty());
    }

    public VideoEffectSpec(double brightness, double contrast, double saturation, boolean grayscale,
            double fadeInSeconds, double fadeOutSeconds, boolean enabled) {
        this(brightness, contrast, saturation, grayscale, fadeInSeconds, fadeOutSeconds, enabled, Optional.empty());
    }

    public VideoEffectSpec(double brightness, double contrast, double saturation, boolean grayscale,
            double fadeInSeconds, double fadeOutSeconds, boolean enabled, Optional<SourceEdgeMask> mask) {
        this(brightness, contrast, saturation, grayscale, fadeInSeconds, fadeOutSeconds, enabled, mask, 0);
    }

    public static final VideoEffectSpec IDENTITY = new VideoEffectSpec(0, 1, 1, false, 0, 0, true);

    public VideoEffectSpec {
        Objects.requireNonNull(mask);
        Objects.requireNonNull(animation);
        Objects.requireNonNull(layer);
        if (mask.isPresent() && layer.mask() != null) throw new IllegalArgumentException("Multiple source masks");
        if (layer.mask() == null && animation.stream().flatMap(a -> a.channels().stream()).anyMatch(c -> c.property().isMask()))
            throw new IllegalArgumentException("Missing animated mask owner");
        new BasicVideoEffect(brightness, contrast, saturation, grayscale,
                fadeInSeconds, fadeOutSeconds, enabled, blurRadiusPixels);
    }

    public static VideoEffectSpec from(BasicVideoEffect effect) {
        return from(effect, Optional.empty());
    }

    public static VideoEffectSpec from(BasicVideoEffect effect, Optional<SourceEdgeMask> mask) {
        return from(effect, mask, Optional.empty());
    }

    public static VideoEffectSpec from(BasicVideoEffect effect, Optional<SourceEdgeMask> mask, Optional<PictureAnimation> animation) {
        return from(effect, mask, animation, PictureLayer.NORMAL);
    }

    public static VideoEffectSpec from(BasicVideoEffect effect, Optional<SourceEdgeMask> mask, Optional<PictureAnimation> animation, PictureLayer layer) {
        Objects.requireNonNull(effect, "effect");
        return new VideoEffectSpec(effect.brightness(), effect.contrast(), effect.saturation(),
                effect.grayscale(), effect.fadeInSeconds(), effect.fadeOutSeconds(), effect.enabled(), mask, effect.blurRadiusPixels(), animation, layer);
    }
}
