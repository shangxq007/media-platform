package com.example.platform.timeline.semantics.effect;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.shared.time.MediaTime;
import java.util.HashMap;
import org.junit.jupiter.api.Test;

class SourceEdgeMaskTest {
    @Test
    void preservesLegacySamplesAndRoundTripsFeatherInBothRepresentations() {
        var end = MediaTime.ofRational(1, 1);
        var old = new SourceEdgeMask(MediaTime.ZERO, 0, end, 1_000_000);
        assertEquals("0@0~1/1@1000000", old.samples());
        assertFalse(old.parameters().containsKey("featherWidthMicros"));
        assertEquals(old, SourceEdgeMask.parseSamples(old.samples()));
        var feathered = new SourceEdgeMask(MediaTime.ZERO, 0, end, 1_000_000, 120_000);
        assertEquals("0@0~1/1@1000000!120000", feathered.samples());
        assertEquals(feathered, SourceEdgeMask.parseSamples(feathered.samples()));
        assertEquals(feathered, SourceEdgeMask.fromParameters(feathered.parameters()));
        assertThrows(IllegalArgumentException.class, () -> SourceEdgeMask.parseSamples(old.samples() + "!0"));
        var invalid = new HashMap<>(feathered.parameters());
        invalid.put("featherWidthMicros", 1.25);
        assertThrows(IllegalArgumentException.class, () -> SourceEdgeMask.fromParameters(invalid));
        invalid.put("featherWidthMicros", 500_001);
        assertThrows(IllegalArgumentException.class, () -> SourceEdgeMask.fromParameters(invalid));
    }
}
