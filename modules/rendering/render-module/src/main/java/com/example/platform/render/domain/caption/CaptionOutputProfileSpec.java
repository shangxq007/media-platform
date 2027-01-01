package com.example.platform.render.domain.caption;

/**
 * Output profile for caption template render.
 * Internal domain model.
 *
 * @param width       output width (e.g., 1920)
 * @param height      output height (e.g., 1080)
 * @param fps         frame rate (e.g., 30)
 * @param container   container format (e.g., "mp4")
 */
public record CaptionOutputProfileSpec(
        int width,
        int height,
        double fps,
        String container) {

    /**
     * Exact rationalization of a legacy decimal fps value (e.g. 29.97 -&gt;
     * 2997/100). Integer fps maps exactly (30.0 -&gt; 30/1). The decimal
     * string is parsed to a rational; no binary floating intermediate.
     */
    com.example.platform.shared.time.FrameRate frameRate() {
        if (!Double.isFinite(fps) || fps <= 0) {
            throw new IllegalArgumentException("FPS must be finite and positive");
        }
        var rate = java.math.BigDecimal.valueOf(fps).stripTrailingZeros();
        if (rate.scale() <= 0) {
            return com.example.platform.shared.time.FrameRate.of(rate.toBigIntegerExact(), 1);
        }
        var denominator = java.math.BigInteger.TEN.pow(rate.scale());
        var gcd = rate.unscaledValue().gcd(denominator);
        return com.example.platform.shared.time.FrameRate.of(
                rate.unscaledValue().divide(gcd), denominator.divide(gcd).longValueExact());
    }

    public static CaptionOutputProfileSpec hd1080p() {
        return new CaptionOutputProfileSpec(1920, 1080, 30.0, "mp4");
    }

    public static CaptionOutputProfileSpec hd720p() {
        return new CaptionOutputProfileSpec(1280, 720, 30.0, "mp4");
    }
}
