package com.example.platform.execution.planning;

import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.shared.time.MediaTime;
import java.util.Set;

/** Bound source presentation geometry and clock. Delivery raster constraints apply at the encoder. */
public record PictureProcessing(int rotation, DisplayGrid display, String range, String matrix, boolean normalizedSdr,
        MediaTime firstPicture, int clockScale) {
    public static final String SDR_PROFILE = "sdr-601-limited-v1";

    public record DisplayGrid(int width, int height) {
        public DisplayGrid {
            if (width < RenderRaster.MIN_DIMENSION || height < RenderRaster.MIN_DIMENSION
                    || width > RenderRaster.MAX_DIMENSION || height > RenderRaster.MAX_DIMENSION
                    || (long) width * height > RenderRaster.MAX_PIXELS)
                throw new IllegalArgumentException("Editing grid exceeds the supported source dimensions");
        }

        public boolean needsFullChromaIntermediate() {
            return ((width | height) & 1) != 0;
        }
    }

    public PictureProcessing {
        if (firstPicture == null || clockScale < 1 || clockScale % firstPicture.timeScale() != 0)
            throw new IllegalArgumentException("Unsupported exact source picture clock");
        if (!Set.of(0, 90, 180, 270).contains(rotation) || display == null && rotation != 0
                || !Set.of("unknown", "limited", "full").contains(range)
                || !Set.of("unknown", "bt601", "bt709").contains(matrix))
            throw new IllegalArgumentException("Unsupported picture processing");
    }

    public PictureProcessing(int rotation, RenderRaster display, String range, String matrix, boolean normalizedSdr) {
        this(rotation, display == null ? null : new DisplayGrid(display.width(), display.height()),
                range, matrix, normalizedSdr, MediaTime.ZERO, 1);
    }

    public boolean usesLogicalGridIntermediate() {
        return display != null && display.needsFullChromaIntermediate();
    }

    public String canonical() {
        String mapping = String.join(":", Integer.toString(rotation), Integer.toString(display == null ? 0 : display.width()),
                Integer.toString(display == null ? 0 : display.height()), range, matrix, normalizedSdr ? "sdr1" : "source",
                firstPicture.toString(), Integer.toString(clockScale));
        return usesLogicalGridIntermediate() ? mapping + ":grid2" : mapping;
    }

    public static PictureProcessing parse(String encoded) {
        String[] parts = encoded.split(":", -1);
        if ((parts.length != 8 && parts.length != 9) || !Set.of("sdr1", "source").contains(parts[5]))
            throw new IllegalArgumentException("Invalid picture processing");
        int width = Integer.parseInt(parts[1]);
        int height = Integer.parseInt(parts[2]);
        var mapping = new PictureProcessing(Integer.parseInt(parts[0]), width == 0 && height == 0 ? null : new DisplayGrid(width, height),
                parts[3], parts[4], "sdr1".equals(parts[5]), MediaTime.parse(parts[6]), Integer.parseInt(parts[7]));
        if (!mapping.canonical().equals(encoded)) throw new IllegalArgumentException("Noncanonical picture mapping");
        return mapping;
    }
}
