package com.example.platform.render.domain.renderplan;

import com.example.platform.fonttext.resolution.FontFallbackPolicy;
import com.example.platform.fonttext.resolution.ResolvedFontRun;
import com.example.platform.fonttext.text.StyledText;
import com.example.platform.fonttext.typography.FontRational;
import com.example.platform.fonttext.typography.TextFrame;
import com.example.platform.timeline.canonical.TextElement;
import com.example.platform.timeline.canonical.SubtitleCueMotion;
import com.example.platform.timeline.canonical.SubtitleCueAnimation;
import com.example.platform.fonttext.typography.SubtitleFontRun;
import com.example.platform.fonttext.typography.SubtitleBlockLayout;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.time.FrameRate;
import java.math.BigInteger;
import com.example.platform.timeline.canonical.TextElementId;
import java.util.List;
import java.util.Objects;

/**
 * ROADMAP20 correction R2 B2: typed logical materialization requirement for a
 * TIMED_TEXT node carrying the COMPLETE authored text rasterization WHAT.
 *
 * <p>Derived MATERIALIZED PROJECTION of the authoritative {@link TextElement}
 * state — the render type does NOT redefine font/text semantics. It preserves
 * the full authored {@link StyledText} (text content, semantic runs, style
 * runs, paragraph style) plus layout, fallback policy, resolved font runs and
 * timing, so a future physical planner can answer WHAT is to be rasterized
 * without re-reading {@code TextElement}:
 * <ul>
 *   <li>what text: {@link #styledText()}.content(),</li>
 *   <li>with what semantics/style: semanticRuns/styleRuns/paragraphStyle,</li>
 *   <li>when: {@link #start()}, {@link #duration()},</li>
 *   <li>into what layout: {@link #frame()},</li>
 *   <li>with what resolved typography: {@link #resolvedFontRuns()},
 *       {@link #fallbackPolicy()} (consumed, never recomputed — Roadmap #19
 *       authority preserved).</li>
 * </ul>
 *
 * <p>No provider-specific raster command or executable renderer; logical
 * materialization only.
 */
public record TimedTextMaterializationRequirement(
        TextElementId id,
        FontRational start,
        FontRational duration,
        StyledText styledText,
        TextFrame frame,
        FontFallbackPolicy fallbackPolicy,
        List<ResolvedFontRun> resolvedFontRuns,
        SubtitleCueMotion subtitleCue) implements RenderMaterializationRequirement {

    public TimedTextMaterializationRequirement(TextElementId id, FontRational start, FontRational duration,
            StyledText styledText, TextFrame frame, FontFallbackPolicy fallbackPolicy, List<ResolvedFontRun> resolvedFontRuns) {
        this(id, start, duration, styledText, frame, fallbackPolicy, resolvedFontRuns, null);
    }

    public TimedTextMaterializationRequirement {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(styledText, "styledText");
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(fallbackPolicy, "fallbackPolicy");
        resolvedFontRuns = resolvedFontRuns != null ? List.copyOf(resolvedFontRuns) : List.of();
    }

    /**
     * Builds the typed projection from an authoritative {@link TextElement}.
     * This is the ONLY supported construction path in the materializer — the
     * render layer never invents text/font semantics.
     */
    public static TimedTextMaterializationRequirement from(TextElement element) {
        return new TimedTextMaterializationRequirement(
                element.id(),
                element.start(),
                element.duration(),
                element.styledText(),
                element.frame(),
                element.fallbackPolicy(),
                element.resolvedFontRuns(), element.subtitleCue());
    }

    public boolean editableCue() {
        return subtitleCue != null;
    }

    /** Render-owned raster request. The worker never receives the canonical text/style model. */
    public record BlockRasterRecipe(String text, int width, int fontSize, String fontProfile, List<SubtitleFontRun> fontRuns) {
        public BlockRasterRecipe(String text, int width, int fontSize, String fontProfile) {
            this(text, width, fontSize, fontProfile, List.of());
        }

        public BlockRasterRecipe {
            SubtitleBlockLayout.validateShape(text, width, fontSize);
            fontProfile = SubtitleBlockLayout.resolveProfile(fontProfile);
            fontRuns = List.copyOf(fontRuns);
            SubtitleFontRun.validate(text, fontRuns);
        }

        public String encodedRunsSuffix() {
            if (fontRuns.isEmpty()) return "";
            return "," + fontRuns.stream().map(SubtitleFontRun::canonical).collect(java.util.stream.Collectors.joining("|"));
        }

        public static BlockRasterRecipe fromEncodedRuns(String text, int width, int size, String profile, String encoded) {
            if (encoded == null) return new BlockRasterRecipe(text, width, size, profile);
            if (encoded.length() > 3200) throw new IllegalArgumentException("Oversized inline subtitle recipe");
            var runs = new java.util.ArrayList<SubtitleFontRun>();
            for (String entry : encoded.split("\\|", -1)) {
                if (!entry.matches("[0-9]{1,3}:[0-9]{1,3}:[a-z0-9-]{1,40}")) {
                    throw new IllegalArgumentException("Malformed inline subtitle recipe");
                }
                var fields = entry.split(":");
                runs.add(new SubtitleFontRun(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), fields[2]));
            }
            return new BlockRasterRecipe(text, width, size, profile, runs);
        }

        public byte[] png(int destinationWidth) {
            return SubtitleBlockLayout.png(text, width, fontSize, fontProfile, destinationWidth, fontRuns);
        }

        public byte[] png(int destinationWidth, RasterRange selection, boolean selected) {
            var range = selection == null ? null
                    : new com.example.platform.fonttext.typography.SubtitleTextRange(selection.start(), selection.end());
            return SubtitleBlockLayout.png(text, width, fontSize, fontProfile, destinationWidth, fontRuns, range, selected);
        }
    }

    public record RasterRange(int start, int end) {}

    public record FadeRaster(RasterRange range, String time, String duration) {
        public static FadeRaster parse(String encoded) {
            if (encoded == null) return null;
            String[] fields = encoded.split(";", -1);
            if (fields.length != 4 || !fields[0].matches("[0-9]{1,3}") || !fields[1].matches("[0-9]{1,3}")) {
                throw new IllegalArgumentException("Malformed subtitle fade recipe");
            }
            return from(new SubtitleCueMotion.SelectedTextFade(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]),
                    fields[2], fields[3]));
        }

        private static FadeRaster from(SubtitleCueMotion.SelectedTextFade fade) {
            return fade == null ? null : new FadeRaster(new RasterRange(fade.start(), fade.end()), fade.time(), fade.duration());
        }

        public String encoded() {
            return range.start() + ";" + range.end() + ";" + time + ";" + duration;
        }
    }

    public record DecorationRaster(long firstFrame, long endFrame, String assetId) {
        public DecorationRaster {
            if (firstFrame < 0 || firstFrame >= endFrame)
                throw new IllegalArgumentException("Invalid subtitle decoration frame interval");
            SubtitleBlockLayout.decoration(assetId);
        }

        public static DecorationRaster parse(String encoded) {
            if (encoded == null) return null;
            String[] fields = encoded.split(";", -1);
            if (fields.length != 3 || !fields[0].matches("[0-9]{1,10}") || !fields[1].matches("[0-9]{1,10}"))
                throw new IllegalArgumentException("Malformed subtitle decoration recipe");
            return new DecorationRaster(Long.parseLong(fields[0]), Long.parseLong(fields[1]), fields[2]);
        }

        public String encoded() {
            return firstFrame + ";" + endFrame + ";" + assetId;
        }

        public byte[] png(int destinationWidth) {
            return SubtitleBlockLayout.decorationPng(assetId, destinationWidth);
        }

        public int size(int destinationWidth) {
            var asset = SubtitleBlockLayout.decoration(assetId);
            return Math.max(1, (int) Math.round(asset.size() * (double) destinationWidth / asset.referenceWidth()));
        }

        public int offset(int width, int destinationWidth) {
            var asset = SubtitleBlockLayout.decoration(assetId);
            double scale = (double) destinationWidth / asset.referenceWidth();
            return (int) Math.round(width * scale) + (int) Math.round(asset.gap() * scale);
        }
    }

    /** Exact authored duration is independent of the clipped render frame bounds. */
    public record AnimationRaster(MediaTime cueDuration, MediaTime entranceDuration, MediaTime exitDuration,
                                  boolean fadeIn, int slideHeightMicros) {
        public AnimationRaster {
            if (cueDuration == null || cueDuration.ticks() <= 0 || entranceDuration == null || exitDuration == null
                    || (slideHeightMicros != 0 && slideHeightMicros != SubtitleCueAnimation.SLIDE_HEIGHT_MICROS)
                    || fadeIn && slideHeightMicros != 0
                    || (entranceDuration.ticks() > 0) != (fadeIn || slideHeightMicros > 0)
                    || (entranceDuration.ticks() == 0 && exitDuration.ticks() == 0)
                    || compare(offset(exact(entranceDuration), exact(exitDuration), false), exact(cueDuration)) > 0) {
                throw new IllegalArgumentException("Invalid subtitle animation raster");
            }
        }

        public static AnimationRaster from(SubtitleCueAnimation animation, MediaTime duration) {
            if (animation == null || !animation.active()) return null;
            return new AnimationRaster(duration,
                    animation.entranceDuration() == null ? MediaTime.ZERO : MediaTime.parse(animation.entranceDuration()),
                    animation.exitDuration() == null ? MediaTime.ZERO : MediaTime.parse(animation.exitDuration()),
                    animation.entrance() == SubtitleCueAnimation.Entrance.FADE_IN,
                    animation.entrance() == SubtitleCueAnimation.Entrance.SLIDE_UP ? SubtitleCueAnimation.SLIDE_HEIGHT_MICROS : 0);
        }

        public static AnimationRaster parse(String encoded) {
            if (encoded == null) return null;
            var values = encoded.split(";", -1);
            if (values.length != 6 || !SubtitleCueAnimation.FORMAT.equals(values[0])
                    || !values[1].matches(SubtitleCueAnimation.POSITIVE_RATIONAL)
                    || !values[2].matches("0|" + SubtitleCueAnimation.POSITIVE_RATIONAL)
                    || !values[3].matches("0|" + SubtitleCueAnimation.POSITIVE_RATIONAL)
                    || !values[4].matches("[01]") || !values[5].matches("[0-9]{1,6}")) {
                throw new IllegalArgumentException("Malformed subtitle animation recipe");
            }
            return new AnimationRaster(MediaTime.parse(values[1]), MediaTime.parse(values[2]), MediaTime.parse(values[3]),
                    "1".equals(values[4]), Integer.parseInt(values[5]));
        }

        public String encoded() { return SubtitleCueAnimation.FORMAT + ";" + phaseToken(); }

        // Provider receives already defined envelope coefficients, not an independently chosen travel.
        public String phaseToken() {
            return cueDuration + ";" + entranceDuration + ";" + exitDuration
                    + ";" + (fadeIn ? "1" : "0") + ";" + slideHeightMicros;
        }
    }

    /** Provider-facing bounded raster recipe and placement. The time is relative to the render extent. */
    public record CueRaster(long firstFrame, long endFrame, MediaTime start, MediaTime elapsed,
                            String samples, BlockRasterRecipe recipe, FadeRaster fade, DecorationRaster decoration,
                            AnimationRaster animation) {
        public CueRaster(long firstFrame, long endFrame, MediaTime start, MediaTime elapsed,
                String samples, BlockRasterRecipe recipe, FadeRaster fade, DecorationRaster decoration) {
            this(firstFrame, endFrame, start, elapsed, samples, recipe, fade, decoration, null);
        }
        public CueRaster(long firstFrame, long endFrame, MediaTime start, MediaTime elapsed,
                String samples, BlockRasterRecipe recipe) {
            this(firstFrame, endFrame, start, elapsed, samples, recipe, null, null);
        }

        public String encodedStyleSuffix() {
            String runs = recipe.encodedRunsSuffix();
            if (fade == null && decoration == null && animation == null) return runs;
            String style = (runs.isEmpty() ? "," : runs) + "," + (fade == null ? "" : fade.encoded());
            if (animation == null) return decoration == null ? style : style + "," + decoration.encoded();
            return style + "," + (decoration == null ? "" : decoration.encoded()) + "," + animation.encoded();
        }
    }

    public java.util.Optional<CueRaster> cueRaster(RenderExtent extent) {
        if (!editableCue()) throw new IllegalArgumentException("Only a pinned subtitle profile can prepare a block raster");
        var cueEnd = offset(start, duration, false);
        var extentStart = exact(extent.start());
        var extentEnd = exact(extent.end());
        if (compare(start, extentEnd) >= 0 || compare(cueEnd, extentStart) <= 0) {
            return java.util.Optional.empty();
        }
        var visibleStart = compare(start, extentStart) > 0 ? start : extentStart;
        var visibleEnd = compare(cueEnd, extentEnd) < 0 ? cueEnd : extentEnd;
        var relativeStart = offset(visibleStart, extentStart, true);
        var relativeEnd = offset(visibleEnd, extentStart, true);
        long firstFrame = firstFrameAtOrAfter(relativeStart, extent.frameRate());
        long endFrame = firstFrameAtOrAfter(relativeEnd, extent.frameRate());
        if (firstFrame == endFrame) return java.util.Optional.empty();
        subtitleCue.requireInside(boundedTime(duration));
        var width = frame.widthConstraint();
        var size = styledText.styleRuns().getFirst().style().fontSize().value();
        if (!width.denominator().equals(java.math.BigInteger.ONE) || !size.denominator().equals(java.math.BigInteger.ONE)) {
            throw new IllegalArgumentException("Subtitle design width and size must be integral");
        }
        return java.util.Optional.of(new CueRaster(firstFrame, endFrame, boundedTime(relativeStart),
                boundedTime(offset(visibleStart, start, true)), cueSamples(), new BlockRasterRecipe(styledText.content().value(),
                        width.numerator().intValueExact(), size.numerator().intValueExact(), subtitleCue.effectiveFontProfile(), subtitleCue.fontRuns()),
                FadeRaster.from(subtitleCue.selectedTextFade()), decorationRaster(extent, firstFrame, endFrame),
                AnimationRaster.from(subtitleCue.animation(), boundedTime(duration))));
    }

    private DecorationRaster decorationRaster(RenderExtent extent, long firstFrame, long endFrame) {
        var decoration = subtitleCue.decoration();
        if (decoration == null || !decoration.enabled()) return null;
        // Check the entire positioned interval in unbounded rationals. Narrow only the
        // frame index, not an intermediate sum or a clipped timeline timestamp.
        var extentStart = exact(extent.start());
        var extentEnd = exact(extent.end());
        var begin = offset(start, exact(MediaTime.parse(decoration.start())), false);
        var finish = offset(start, exact(MediaTime.parse(decoration.end())), false);
        if (compare(begin, extentEnd) >= 0 || compare(finish, extentStart) <= 0) return null;
        long first = compare(begin, extentStart) > 0
                ? Math.max(firstFrame, firstFrameAtOrAfter(offset(begin, extentStart, true), extent.frameRate())) : firstFrame;
        long end = compare(finish, extentEnd) < 0
                ? Math.min(endFrame, firstFrameAtOrAfter(offset(finish, extentStart, true), extent.frameRate())) : endFrame;
        return first < end ? new DecorationRaster(first, end, decoration.assetId()) : null;
    }

    private static MediaTime boundedTime(FontRational value) {
        if (ExactTextTimelineTimeProjection.project(value) instanceof ExactTextTimelineTimeProjection.Projected result) {
            return result.mediaTime();
        }
        throw new IllegalArgumentException("Subtitle timing cannot be projected exactly");
    }

    private static FontRational exact(MediaTime time) {
        return FontRational.of(time.ticks(), time.timeScale());
    }

    private static FontRational offset(FontRational left, FontRational right, boolean subtract) {
        var a = left.numerator().multiply(right.denominator());
        var b = right.numerator().multiply(left.denominator());
        return new FontRational(subtract ? a.subtract(b) : a.add(b),
                left.denominator().multiply(right.denominator()));
    }

    private static int compare(FontRational left, FontRational right) {
        return left.numerator().multiply(right.denominator()).compareTo(right.numerator().multiply(left.denominator()));
    }

    private static long firstFrameAtOrAfter(FontRational time, FrameRate rate) {
        var n = time.numerator().multiply(rate.numerator());
        var d = time.denominator().multiply(BigInteger.valueOf(rate.denominator()));
        return n.add(d).subtract(BigInteger.ONE).divide(d).longValueExact();
    }

    public String cueSamples() {
        if (subtitleCue.keys().isEmpty()) return "0;" + SubtitleCueMotion.STATIC_X + ";" + SubtitleCueMotion.STATIC_Y + ";1000000";
        return subtitleCue.keys().stream().map(k -> k.time() + ";" + k.xMicros() + ";" + k.yMicros() + ";" + k.opacityMicros())
                .collect(java.util.stream.Collectors.joining("|"));
    }

    @Override
    public String variantKey() {
        return "TIMED_TEXT";
    }

    /** Exact coverage and a concrete style are required to rasterize a text stream. */
    public boolean hasStyledContentWithin(RenderExtent extent) {
        var first = ExactTextTimelineTimeProjection.project(start);
        var last = ExactTextTimelineTimeProjection.projectEnd(start, duration);
        return first instanceof ExactTextTimelineTimeProjection.Projected begin
                && last instanceof ExactTextTimelineTimeProjection.Projected end
                && !begin.mediaTime().isLessThan(extent.start()) && !end.mediaTime().isGreaterThan(extent.end())
                && !styledText.content().value().isEmpty() && !styledText.styleRuns().isEmpty();
    }
}
