package com.example.platform.timeline.canonicalmodel;

import java.util.Arrays;
import java.util.List;

/** Direction in which both pictures travel in output space. */
public enum HorizontalPushDirection {
    LEFT, RIGHT;

    public static List<String> wireValues() {
        return Arrays.stream(values()).map(Enum::name).toList();
    }
}
