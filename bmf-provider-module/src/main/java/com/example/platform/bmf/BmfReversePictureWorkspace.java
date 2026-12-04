package com.example.platform.bmf;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

/** Disk and decoded-window bounds for the CPU reverse-picture stage, not editorial limits. */
public final class BmfReversePictureWorkspace {
    public static final long DEFAULT_BYTES = 3L * 1024 * 1024 * 1024;
    private static final int MAX_DIMENSION = 4096;
    private static final int MAX_PIXELS = 4096 * 2160;
    private static final int WINDOW_PICTURES = 4;

    private BmfReversePictureWorkspace() {}

    public static long requireLimit(long bytes) {
        if (bytes <= 0 || bytes > DEFAULT_BYTES) throw new IllegalArgumentException("Invalid reverse workspace byte limit");
        return bytes;
    }

    static List<String> tokens(long limit) {
        return List.of(Integer.toString(MAX_DIMENSION), Integer.toString(MAX_PIXELS),
                Long.toString(requireLimit(limit)), Integer.toString(WINDOW_PICTURES));
    }

    static boolean validTokens(List<String> tokens) {
        try {
            return tokens.size() == 4 && tokens.equals(tokens(Long.parseLong(tokens.get(2))));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** Reserve the actual packed sampling format for each distinct decoded picture, bounded by output ticks. */
    public static Optional<String> rejection(int width, int height, BigInteger pictures, long bytes) {
        return rejection(width, height, pictures, bytes, false);
    }

    public static Optional<String> rejection(int width, int height, BigInteger pictures, long bytes, boolean fullChroma) {
        requireLimit(bytes);
        if (Math.max(width, height) > MAX_DIMENSION || (long) width * height > MAX_PIXELS) {
            return Optional.of("the source raster " + width + "×" + height
                    + " exceeds the reverse picture limit. Use a smaller source.");
        }
        long packed = fullChroma ? 3L * width * height : (long) width * height + 2L * ((width + 1) / 2) * ((height + 1) / 2);
        var required = pictures.multiply(BigInteger.valueOf(packed));
        if (required.compareTo(BigInteger.valueOf(bytes)) > 0) {
            return Optional.of("the reverse picture workspace requires up to " + required + " bytes, above the "
                    + bytes + " byte limit. Export a shorter range, lower the output frame rate, or use a smaller source.");
        }
        return Optional.empty();
    }
}
