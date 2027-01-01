package com.example.platform.operation.application;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.semantics.effect.PositionKeys;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import org.junit.jupiter.api.Test;

class TransitionCompositionRecipeTest {
    @Test
    void loadsBothVersionedPresetsFromOneDataResource() {
        var presets = new TransitionCompositionRecipe(null, null, null).presets();
        assertEquals(2, presets.size());
        assertTrue(presets.stream().allMatch(p -> p.id().endsWith(".v1")));
        assertNotEquals(presets.get(0).defaults(), presets.get(1).defaults());
    }

    @Test
    void retainsUnrotatedCompensationWithExactFixedPointRounding() {
        var end = MediaTime.ofRational(2, 1);
        var transform = new VideoTransform(0, 0, 1_000_000, 875_005, 0,
                125_000, 625_000, 200_000, 800_000, 1_000_000);
        assertEquals(new PositionKeys.Key(end, -100_000, -87_501),
                TransitionCompositionRecipe.pushInEndpoint(end, CompositionAspectRatio.DEFAULT, transform, 1_200_000, 0, 0));
    }

    @Test
    void quarterTurnSwapsPixelExtentsAndKeepsOffsetsInCanvasAxes() {
        var end = MediaTime.ofRational(2, 1);
        // 320x240 at 90 degrees becomes a 240x320 footprint.
        var transform = new VideoTransform(134_375, -162_500, 1_000_000, 1_000_000, 90_000_000,
                125_000, 625_000, 200_000, 800_000, 1_000_000);
        assertEquals(new PositionKeys.Key(end, 104_375, -215_833),
                TransitionCompositionRecipe.pushInEndpoint(end, CompositionAspectRatio.DEFAULT, transform, 1_080_000, 0, 0));
        assertEquals(new PositionKeys.Key(end, 40_625, -329_167),
                TransitionCompositionRecipe.pushInEndpoint(end, CompositionAspectRatio.DEFAULT, transform, 1_250_000, 0, 0));
        assertEquals(new PositionKeys.Key(end, 56_250, -379_167),
                TransitionCompositionRecipe.pushInEndpoint(end, CompositionAspectRatio.DEFAULT, transform, 1_250_000, 15_625, -50_000));
    }

    @Test
    void nonQuadrantalRotationUsesBothScaledAxesAndTheAuthoredPortraitAspect() {
        var end = MediaTime.ofRational(2, 1);
        var transform = new VideoTransform(100_000, -160_000, 850_000, 1_100_000, -30_000_000,
                0, 1_000_000, 0, 1_000_000, 1_000_000);
        // Width/W = 0.85*cos(30) + 1.10*(16/9)*sin(30).
        // Height/H = 0.85*(9/16)*sin(30) + 1.10*cos(30).
        assertEquals(new PositionKeys.Key(end, -64_237, -343_961),
                TransitionCompositionRecipe.pushInEndpoint(end, new CompositionAspectRatio(9, 16), transform,
                        1_250_000, 50_000, -35_000));
    }
}
