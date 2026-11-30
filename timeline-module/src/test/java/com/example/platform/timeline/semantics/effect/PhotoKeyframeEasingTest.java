package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoKeyframeEasingTest {
    private static final MediaTime START = MediaTime.parse("2/1");
    private static final MediaTime MIDDLE = MediaTime.parse("4/1");
    private static final MediaTime END = MediaTime.parse("11/2");

    @Test
    void positionReusesCanonicalInterpolationAndKeepsItsNeighborLinear() {
        var keys = new PositionKeys(List.of(
                new PositionKeys.Key(START, 700000, 375000, PhotoKeyframeEasing.SMOOTHSTEP),
                new PositionKeys.Key(MIDDLE, 250000, 300000),
                new PositionKeys.Key(END, 450000, 400000)));
        var x = keys.curve("photo", true, null);
        var y = keys.curve("photo", false, null);
        assertEquals(List.of("SMOOTHSTEP", "LINEAR", "LINEAR"),
                x.keyframes().stream().map(k -> k.interpolation()).toList());
        assertEquals(keys, PositionKeys.forClip(List.of(x, y), "photo").orElseThrow());
        assertEquals("2/1;700000;375000;S|4/1;250000;300000|11/2;450000;400000", keys.canonicalSamples());
        assertEquals(keys, PositionKeys.parseSamples(keys.canonicalSamples()));
        var mismatched = PositionKeys.parseSamples("2/1;700000;375000|4/1;250000;300000|11/2;450000;400000");
        assertThrows(IllegalArgumentException.class,
                () -> PositionKeys.forClip(List.of(x, mismatched.curve("photo", false, null)), "photo"));
    }

    @Test
    void scaleKeepsOldLinearSamplesAndCarriesEasingToItsLocalClock() {
        var historical = ScaleKeys.parseSamples("2/1;1000000|4/1;1750000");
        assertEquals("2/1;1000000|4/1;1750000", historical.canonicalSamples());
        assertFalse(historical.hasEasing());
        var edited = ScaleKeys.parseSamples("2/1;1000000;S|4/1;1750000");
        assertEquals("0;1000000;S|2/1;1750000", edited.relativeTo(START).canonicalSamples());
        assertEquals(edited, ScaleKeys.forClip(List.of(edited.curve("photo", historical.curve("photo", null))), "photo").orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> ScaleKeys.parseSamples("2/1;1000000|4/1;1750000;S"));
        assertThrows(IllegalArgumentException.class, () -> ScaleKeys.parseSamples("2/1;1000000;UNKNOWN|4/1;1750000"));
    }
}
