package com.example.platform.timeline.canonicalmodel;

import java.util.Arrays;
import java.util.List;

/** Output-space reveal direction, independent of source playback. */
public enum WipeRevealDirection {
    LEFT_TO_RIGHT, RIGHT_TO_LEFT, TOP_TO_BOTTOM, BOTTOM_TO_TOP;

    public boolean vertical() {
        return this == TOP_TO_BOTTOM || this == BOTTOM_TO_TOP;
    }

    public static List<String> wireValues() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
