package com.example.platform.timeline.canonicalmodel;

import java.util.Arrays;
import java.util.List;

/** Reveal-edge interpolation only. SMOOTHSTEP is q = p²(3 − 2p), with p clamped to [0, 1]. */
public enum WipeCurve {
    LINEAR, SMOOTHSTEP;

    public static List<String> wireValues() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
