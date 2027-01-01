package com.example.platform.artifact.contract;

import java.util.List;

/** Versioned observation of one pinned original stream. Missing container declarations stay null.
 * Native video durations use the stream time base. Audio lengths are decoded sample counts. */
public record SourceStreamEvidence(
        String probeVersion, int streamIndex, String nativeTimeBase, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Long startPts, String commonOrigin,
        String sampleAspectRatio, Integer displayRotationDegrees, String displayMatrix, Integer displayWidth,
        Integer displayHeight, String colorRange, String matrix, String primaries, String transfer,
        String channelLayout, List<Sample> samples, SourceColorSignal containerColor, SourceColorSignal elementaryColor) {
    public record Sample(@com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) long pts,
                         @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) long units,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Long samplePts,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Boolean intraFrame) {
        public Sample(long pts, long units, Long samplePts) { this(pts, units, samplePts, null); }
        public Sample(long pts,long units) { this(pts,units,null); }
        public Sample {
            if (units < 1) throw new IllegalArgumentException("Positive decoded duration required");
        }
    }
    public boolean conflictingColorSignals() {return containerColor!=null && containerColor.conflicts(elementaryColor);}
    public SourceStreamEvidence {
        if (!"source-observation-v2".equals(probeVersion) || streamIndex < 0)
            throw new IllegalArgumentException("Invalid source observation identity");
        samples = samples == null ? null : List.copyOf(samples);
    }
}
