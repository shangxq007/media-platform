package com.example.platform.operation.application;

import com.example.platform.timeline.canonical.CompositionAspectRatio;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SourcePlacementGeometryTest {
    @Test
    void fitsTurnedAnamorphicDisplayInsideLandscapeComposition() {
        var portrait = SourcePlacementGeometry.fit(new CompositionAspectRatio(27,64),new CompositionAspectRatio(16,9));
        assertThat(portrait.scaleXMicros()).isEqualTo(237305);
        assertThat(portrait.scaleYMicros()).isEqualTo(1000000);
        assertThat(portrait.positionXMicros()).isEqualTo(381347);
        var wide = SourcePlacementGeometry.fit(new CompositionAspectRatio(64,27),new CompositionAspectRatio(16,9));
        assertThat(wide.scaleYMicros()).isEqualTo(750000);
        assertThat(wide.positionYMicros()).isEqualTo(125000);
    }
}

