package com.example.platform.operation.batch;

import com.example.platform.shared.time.MediaTime;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Recomputable coordinates of a reviewed pair, separate from the decoded preview images. */
@org.springframework.modulith.NamedInterface("batch")
public record DetectedSplitFramePair(
        String format, String artifactId, String contentDigest, String streamId, String sourceStart,
        String sourceEnd, String playbackOrigin, String timeBase, String boundaryPts, String beforePts, String afterPts) {

    public static final String FORMAT = "cut-frame-pair.v1";
    public static final String ID_PATTERN = "[^\\x00-\\x1f\\x7f]{1,256}";
    public static final String PTS_PATTERN = "(0|-?[1-9][0-9]{0,18})";
    public static final String RATIONAL_PATTERN = "(0|-?[1-9][0-9]{0,37})/[1-9][0-9]{0,37}";
    public static final List<String> FIELDS = List.of("format", "artifactId", "contentDigest", "streamId",
            "sourceStart", "sourceEnd", "playbackOrigin", "timeBase", "boundaryPts", "beforePts", "afterPts");

    public DetectedSplitFramePair {
        if (!FORMAT.equals(format) || !validId(artifactId) || !validId(streamId)
                || contentDigest == null || !contentDigest.matches(ProposalBasis.DIGEST_PATTERN)) {
            throw new IllegalArgumentException("Invalid reviewed frame-pair source");
        }
        var start = exactRational(sourceStart);
        var end = exactRational(sourceEnd);
        exactRational(playbackOrigin);
        var tick = exactRational(timeBase);
        if (start[0].signum() < 0 || start[0].multiply(end[1]).compareTo(end[0].multiply(start[1])) >= 0
                || tick[0].signum() <= 0) {
            throw new IllegalArgumentException("Invalid reviewed frame-pair trim or clock");
        }
        long boundary = exactPts(boundaryPts);
        long before = exactPts(beforePts);
        long after = exactPts(afterPts);
        if (before == after || boundary != Math.max(before, after)) {
            throw new IllegalArgumentException("Invalid reviewed frame-pair boundary");
        }
    }

    /** Compare source-relative coordinates exactly, including clocks wider than MediaTime. */
    public boolean matchesSourceBoundary(MediaTime plannedBoundary, boolean reverse) {
        String expectedPts = reverse ? beforePts : afterPts;
        if (!boundaryPts.equals(expectedPts)) return false;
        var tick = exactRational(timeBase);
        var origin = exactRational(playbackOrigin);
        var recordedNumerator = new BigInteger(expectedPts).multiply(tick[0]).multiply(origin[1])
                .subtract(origin[0].multiply(tick[1]));
        var recordedDenominator = tick[1].multiply(origin[1]);
        return recordedNumerator.multiply(BigInteger.valueOf(plannedBoundary.timeScale()))
                .equals(recordedDenominator.multiply(BigInteger.valueOf(plannedBoundary.ticks())));
    }

    public String referenceDigest() {
        var bytes = (String.join("\n", format, artifactId, contentDigest, streamId, sourceStart, sourceEnd,
                playbackOrigin, timeBase, boundaryPts, beforePts, afterPts) + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean validId(String value) {
        return value != null && !value.isBlank() && value.matches(ID_PATTERN)
                && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    private static long exactPts(String value) {
        if (value == null || !value.matches(PTS_PATTERN)) {
            throw new IllegalArgumentException("Invalid reviewed frame native PTS");
        }
        return Long.parseLong(value);
    }

    private static BigInteger[] exactRational(String value) {
        if (value == null || !value.matches(RATIONAL_PATTERN)) {
            throw new IllegalArgumentException("Invalid reviewed frame-pair rational");
        }
        var parts = value.split("/");
        var numerator = new BigInteger(parts[0]);
        var denominator = new BigInteger(parts[1]);
        if (!numerator.gcd(denominator).equals(BigInteger.ONE)) {
            throw new IllegalArgumentException("Reviewed frame-pair rational must be reduced");
        }
        return new BigInteger[]{numerator, denominator};
    }
}
