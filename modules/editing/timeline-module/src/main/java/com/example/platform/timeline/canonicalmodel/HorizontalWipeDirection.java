package com.example.platform.timeline.canonicalmodel;

import java.util.Arrays;
import java.util.List;

/** Direction of the incoming reveal in output space, not the clip playback direction. */
public enum HorizontalWipeDirection {
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT;

    public static List<String> wireValues() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
