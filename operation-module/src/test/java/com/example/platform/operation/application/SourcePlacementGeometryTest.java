package com.example.platform.operation.application;

import com.example.platform.timeline.canonical.CompositionAspectRatio;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SourcePlacementGeometryTest {
    @Test
    void fitsTurnedAnamorphicDisplayInsideLandscapeComposition() {
        var portrait = SourcePlacementGeometry.fit(new CompositionAspectRatio(27,64),new CompositionAspectRatio(16,9));
        assertEquals(237305, portrait.scaleXMicros());
        assertEquals(1000000, portrait.scaleYMicros());
        assertEquals(381347, portrait.positionXMicros());
        var wide = SourcePlacementGeometry.fit(new CompositionAspectRatio(64,27),new CompositionAspectRatio(16,9));
        assertEquals(750000, wide.scaleYMicros());
        assertEquals(125000, wide.positionYMicros());
    }
}

