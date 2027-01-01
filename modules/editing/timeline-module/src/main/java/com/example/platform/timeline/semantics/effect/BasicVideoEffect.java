package com.example.platform.timeline.semantics.effect;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Canonical clip-local basic video effect (R1).
 * Defaults are identity and do not alter an existing clip.
 */
public record BasicVideoEffect(
        double brightness,
        double contrast,
        double saturation,
        boolean grayscale,
        double fadeInSeconds,
        double fadeOutSeconds,
        boolean enabled,
        int blurRadiusPixels) {

    public static final String EFFECT_KEY = "video.basic";
    public static final String FORMAT = "rgb-basic-v1";
    public static final BasicVideoEffect IDENTITY = new BasicVideoEffect(0, 1, 1, false, 0, 0, true);

    /** Integer source-raster radius for each pass of a clamped separable box blur. */
    public static final int MAX_BLUR_RADIUS = 32;

    public BasicVideoEffect(double brightness, double contrast, double saturation, boolean grayscale,
            double fadeInSeconds, double fadeOutSeconds, boolean enabled) {
        this(brightness, contrast, saturation, grayscale, fadeInSeconds, fadeOutSeconds, enabled, 0);
    }

    public BasicVideoEffect {
        requireBlurRadius(blurRadiusPixels);
        requireFinite(brightness, "brightness");
        requireFinite(contrast, "contrast");
        requireFinite(saturation, "saturation");
        requireFinite(fadeInSeconds, "fadeInSeconds");
        requireFinite(fadeOutSeconds, "fadeOutSeconds");
        if (brightness < -1 || brightness > 1) {
            throw new IllegalArgumentException("brightness must be in [-1,1]");
        }
        if (contrast < 0 || contrast > 2) {
            throw new IllegalArgumentException("contrast must be in [0,2]");
        }
        if (saturation < 0 || saturation > 2) {
            throw new IllegalArgumentException("saturation must be in [0,2]");
        }
        if (fadeInSeconds < 0 || fadeOutSeconds < 0) {
            throw new IllegalArgumentException("fade durations must be >= 0");
        }
    }

    /** The stored video.basic R1 operation parameters. */
    public static BasicVideoEffect fromParameters(Map<String, Object> parameters) {
        var expected = Set.of("format", "brightness", "contrast", "saturation", "grayscale",
                "fadeInSeconds", "fadeOutSeconds", "enabled");
        var keys = new java.util.HashSet<>(parameters.keySet());
        keys.remove("blurRadiusPixels");
        if (!keys.equals(expected)
                || !FORMAT.equals(parameters.get("format"))
                || !(parameters.get("brightness") instanceof Number brightness)
                || !(parameters.get("contrast") instanceof Number contrast)
                || !(parameters.get("saturation") instanceof Number saturation)
                || !(parameters.get("grayscale") instanceof Boolean grayscale)
                || !(parameters.get("fadeInSeconds") instanceof Number fadeIn)
                || !(parameters.get("fadeOutSeconds") instanceof Number fadeOut)
                || !(parameters.get("enabled") instanceof Boolean enabled)) {
            throw new IllegalArgumentException("Invalid video.basic R1 parameters");
        }
        return new BasicVideoEffect(brightness.doubleValue(), contrast.doubleValue(), saturation.doubleValue(),
                grayscale, fadeIn.doubleValue(), fadeOut.doubleValue(), enabled,
                requireBlurRadius(parameters.getOrDefault("blurRadiusPixels", 0)));
    }

    public Map<String, Object> toParameters() {
        Map<String, Object> parameters = Map.of("format", FORMAT, "brightness", brightness, "contrast", contrast,
                "saturation", saturation, "grayscale", grayscale, "fadeInSeconds", fadeInSeconds,
                "fadeOutSeconds", fadeOutSeconds, "enabled", enabled);
        if (blurRadiusPixels == 0) return parameters;
        var present = new HashMap<>(parameters);
        present.put("blurRadiusPixels", blurRadiusPixels);
        return Map.copyOf(present);
    }

    public static int requireBlurRadius(Object value) {
        if (value instanceof Integer radius && radius >= 0 && radius <= MAX_BLUR_RADIUS) return radius;
        if (value instanceof Long radius && radius >= 0 && radius <= MAX_BLUR_RADIUS) return radius.intValue();
        throw new IllegalArgumentException("blurRadiusPixels must be an integer in [0,32]");
    }

    private static void requireFinite(double value, String name) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    public boolean identity() {
        return brightness == 0 && contrast == 1 && saturation == 1
                && !grayscale && fadeInSeconds == 0 && fadeOutSeconds == 0 && blurRadiusPixels == 0;
    }
}
