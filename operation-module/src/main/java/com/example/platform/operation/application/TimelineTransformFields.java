package com.example.platform.operation.application;

import com.example.platform.timeline.semantics.effect.VideoTransform;
import java.util.Map;

final class TimelineTransformFields {
    private TimelineTransformFields() {}
    static Map<String, Object> encode(VideoTransform transform) {
        var fields = new java.util.HashMap<String, Object>(Map.ofEntries(Map.entry("format", transform.format()),
                Map.entry("positionXMicros", transform.positionXMicros()), Map.entry("positionYMicros", transform.positionYMicros()),
                Map.entry("scaleXMicros", transform.scaleXMicros()), Map.entry("scaleYMicros", transform.scaleYMicros()),
                Map.entry("rotationMicroDegrees", transform.rotationMicroDegrees()), Map.entry("cropLeftMicros", transform.cropLeftMicros()),
                Map.entry("cropRightMicros", transform.cropRightMicros()), Map.entry("cropTopMicros", transform.cropTopMicros()),
                Map.entry("cropBottomMicros", transform.cropBottomMicros()), Map.entry("opacityMicros", transform.opacityMicros())));
        var p = transform.pivot();
        if (p != null) fields.put("pivot", Map.of("xMicros", p.xMicros(), "yMicros", p.yMicros(),
                "mirrorX", p.mirrorX(), "mirrorY", p.mirrorY()));
        return Map.copyOf(fields);
    }
}
