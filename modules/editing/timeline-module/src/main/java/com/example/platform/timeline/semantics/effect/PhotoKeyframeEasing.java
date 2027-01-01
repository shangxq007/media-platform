package com.example.platform.timeline.semantics.effect;

/** Outgoing interval interpolation for Position and Scale on a verified still photo. */
public enum PhotoKeyframeEasing {
    LINEAR, SMOOTHSTEP;

    // The original worker sample format stays unchanged for linear keys.
    public String sampleSuffix() { return this == SMOOTHSTEP ? ";S" : ""; }

    static PhotoKeyframeEasing parseSample(String[] fields, int linearLength) {
        if (fields.length == linearLength) return LINEAR;
        if (fields.length == linearLength + 1 && fields[linearLength].equals("S")) return SMOOTHSTEP;
        throw new IllegalArgumentException("Invalid photo key sample");
    }

    public static PhotoKeyframeEasing parse(String value) {
        if ("LINEAR".equals(value)) return LINEAR;
        if ("SMOOTHSTEP".equals(value)) return SMOOTHSTEP;
        throw new IllegalArgumentException("Photo key easing must be LINEAR or SMOOTHSTEP");
    }
}
