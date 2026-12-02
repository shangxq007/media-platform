package com.example.platform.artifact.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.artifact.contract.ArtifactSourceFacts.DecodedCoverage;
import com.example.platform.artifact.contract.ArtifactSourceFacts.PlaybackInterval;
import java.util.List;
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

    private static PlaybackInterval span(String from, String to) {
        return new PlaybackInterval(MediaTime.parse(from), MediaTime.parse(to));
    }

    private static ArtifactSourceFacts facts(int rawVideos, DecodedCoverage coverage) {
        var picture = new ArtifactSourceFacts.Stream("s0", ArtifactSourceFacts.Kind.VIDEO, MediaTime.parse("3/1"),
                null, false, null, coverage);
        return new ArtifactSourceFacts(MediaTime.parse("4/1"), List.of(picture),
                new ArtifactSourceFacts.StreamCounts(rawVideos, 0));
    }

    @Test
    void registrationChecksEveryDecodedIntervalIncludingAFractionalOverrun() {
        var shot = rendition("3/1", ShotRendition.Pass.FINAL, end);
        var fits = new DecodedCoverage(List.of(span("1/2", "1/1"), span("2/1", "3/1")));
        assertTrue(shot.registrationIssue(facts(1, fits)).isEmpty());
        var overrun = new DecodedCoverage(List.of(span("0/1", "1/1"), span("2/1", "3000000001/1000000000")));
        assertTrue(shot.registrationIssue(facts(1, overrun)).orElseThrow().contains(
                "Out-of-bounds picture [3/1, 3000000001/1000000000)"));
    }

    @Test
    void registrationRequiresVerifiedCoverageAndAnUnambiguousRawVideoSelection() {
        var shot = rendition("3/1", ShotRendition.Pass.PREVIS, end);
        var coverage = new DecodedCoverage(List.of(span("0/1", "1/1")));
        assertTrue(shot.registrationIssue(facts(2, coverage)).orElseThrow().contains("2 video streams"));
        assertTrue(shot.registrationIssue(facts(1, null)).orElseThrow().contains("verified timed picture coverage"));
    }
}
