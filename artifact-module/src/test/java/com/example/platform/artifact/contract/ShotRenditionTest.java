package com.example.platform.artifact.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShotRenditionTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ShotRendition.Position start = new ShotRendition.Position(-600, 0, 0);
    private final ShotRendition.Position end = new ShotRendition.Position(600, 0, 0);

    private ShotRendition rendition(String duration, ShotRendition.Pass pass, ShotRendition.Position target) {
        return new ShotRendition(new ShotRendition.Intent("camera-shot.v1", "dolly", start, target, 60000, duration), pass);
    }

    @Test
    void cameraIntentDeterminesVersionIndependentlyOfPassAndRationalSpelling() throws Exception {
        var previs = rendition("6/2", ShotRendition.Pass.PREVIS, end);
        var shaded = rendition("3/1", ShotRendition.Pass.FINAL, end);
        assertEquals(previs.shotVersion(), shaded.shotVersion());
        assertNotEquals(previs.shotVersion(), rendition("3/1", ShotRendition.Pass.PREVIS, start).shotVersion());
        var stored = json.valueToTree(shaded);
        assertEquals(shaded.shotVersion(), stored.path("shotVersion").asText());
        assertEquals(shaded, json.treeToValue(stored, ShotRendition.class));
        assertThrows(IllegalArgumentException.class, () -> rendition("0/1", ShotRendition.Pass.PREVIS, end));
    }
}
