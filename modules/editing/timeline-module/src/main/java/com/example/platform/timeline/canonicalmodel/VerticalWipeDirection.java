package com.example.platform.timeline.canonicalmodel;

import java.util.Arrays;
import java.util.List;

/** Direction of the incoming reveal in output space, not the clip playback direction. */
public enum VerticalWipeDirection {
    TOP_TO_BOTTOM,
    BOTTOM_TO_TOP;

    public static List<String> wireValues() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
