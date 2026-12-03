package com.example.platform.render.domain.renderplan;

import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.clip.MediaClip;
import java.util.Objects;
import java.util.Optional;

/**
 * Exact sample window (start, end, frameRate). Half-open [start, end) unless it
 * is a freeze point, where a zero-length [pos, pos] window is allowed (C9/C11).
 * All time math is exact rational — no double.
 *
 * @param start     window start (inclusive, exact)
 * @param end       window end (exclusive, exact; equal to start only for freeze points)
 * @param frameRate exact output frame rate for frame-conversion boundaries
 * @param sourceRate forward source seconds per timeline second, normally 1/1
 * @param audioTrim authored half-open source bounds for retimed audio, independent of the output range
 */
public record RenderSampleWindow(MediaTime start, MediaTime end, FrameRate frameRate,
                                 MediaClip.Rational sourceRate,
                                 Optional<AudioTrim> audioTrim) {

    public RenderSampleWindow(MediaTime start, MediaTime end, FrameRate frameRate, MediaClip.Rational sourceRate) {
        this(start, end, frameRate, sourceRate, Optional.empty());
    }

    public RenderSampleWindow(MediaTime start, MediaTime end, FrameRate frameRate) {
        this(start, end, frameRate, new MediaClip.Rational(1, 1));
    }

    public boolean retimed() {
        return sourceRate.numerator() != sourceRate.denominator();
    }

    public RenderSampleWindow {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(frameRate, "frameRate");
        Objects.requireNonNull(sourceRate, "sourceRate");
        Objects.requireNonNull(audioTrim, "audioTrim");
        if (audioTrim.isPresent() && (sourceRate.numerator() == sourceRate.denominator()
                || !audioTrim.orElseThrow().covers(start, end))) {
            throw new IllegalArgumentException("authored audio trim must cover the retimed source window");
        }
        if (start.isEqualTo(end) && sourceRate.numerator() != sourceRate.denominator()) {
            throw new IllegalArgumentException("a point window cannot be retimed");
        }
        if (start.isGreaterThan(end)) {
            throw new IllegalArgumentException("sample window start must be <= end");
        }
    }

    public record AudioTrim(MediaTime start, MediaTime end) {
        public AudioTrim {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (start.isLessThan(MediaTime.ZERO) || !start.isLessThan(end)) {
                throw new IllegalArgumentException("authored audio trim must be nonnegative and nonempty");
            }
        }

        public boolean covers(MediaTime from, MediaTime to) {
            return !from.isLessThan(start) && !to.isGreaterThan(end);
        }
    }

    /** True when this is a zero-length freeze point window [pos, pos]. */
    public boolean isFreezePoint() {
        return start.isEqualTo(end);
    }
}
