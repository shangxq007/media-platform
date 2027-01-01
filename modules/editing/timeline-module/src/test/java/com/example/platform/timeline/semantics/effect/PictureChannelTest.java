package com.example.platform.timeline.semantics.effect;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PictureChannelTest {
    @Test
    void survivingLegacyPositionAxisKeepsItsClockAndOwnership() {
        var start = MediaTime.parse("1/2");
        var position = new PositionKeys(List.of(
                new PositionKeys.Key(MediaTime.parse("26/45"), 480000, 540000, PhotoKeyframeEasing.SMOOTHSTEP),
                new PositionKeys.Key(MediaTime.parse("5/2"), 530000, 480000)));
        var x = position.curve("picture", true, null);
        var y = position.curve("picture", false, null);
        assertTrue(PictureAnimation.localProjection(List.of(x, y), "picture", null, start).isEmpty());
        var surviving = PictureAnimation.localProjection(List.of(y), "picture", null, start).orElseThrow();
        assertEquals(PictureChannel.Property.POSITION_Y, surviving.channels().getFirst().property());
        var first = surviving.channels().getFirst().keys().getFirst();
        assertEquals(MediaTime.parse("7/90"), first.time());
        assertEquals(540000, first.value());
        assertEquals("SMOOTHSTEP", first.easing().canonical());
        assertEquals("float", y.valueType());
        assertEquals("position-y-picture/26/45", y.keyframes().getFirst().keyframeId());
    }

    private static com.example.platform.timeline.canonical.TimelineClip clip(String start, String end, String trimEnd) {
        return new com.example.platform.timeline.canonical.TimelineClip("picture", "stream", "source", "a".repeat(64),
                MediaTime.parse(start), MediaTime.parse(end), MediaTime.ZERO, MediaTime.parse(trimEnd), "MEDIA_STREAM",
                com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping.identity());
    }

    @Test void moveEarlierPreservesLocalAndHistoricalKeysAndTrimStillChecksTheExclusiveEnd() {
        var before = clip("5/1", "8/1", "3/1");
        var after = clip("1/2", "7/2", "3/1");
        var legacy = new PositionKeys(List.of(new PositionKeys.Key(MediaTime.parse("6/1"), 1, 2),
                new PositionKeys.Key(MediaTime.parse("7/1"), 3, 4))).curve("picture", false, null);
        var local = new PictureChannel(PictureChannel.Property.ROTATION, List.of(
                new PictureChannel.Key(MediaTime.parse("7/90"), 5, IntervalEasing.LINEAR)))
                .bind("picture", null, before.getStartTime());
        var original = List.of(legacy, local);
        var moved = PictureAnimation.retime(original, before, after, false);
        assertEquals(local, moved.getLast());
        assertEquals(MediaTime.parse("3/2"), moved.getFirst().keyframes().getFirst().time());
        assertEquals(MediaTime.parse("5/2"), moved.getFirst().keyframes().getLast().time());
        assertEquals(PictureAnimation.forClip(original, before), PictureAnimation.forClip(moved, after));
        assertEquals(original, PictureAnimation.retime(moved, after, before, false));
        assertThrows(IllegalArgumentException.class,
                () -> PictureAnimation.retime(original, before, clip("5/1", "7/1", "2/1"), true));
    }

    @Test
    void solvesSharedCurveVectors() throws Exception {
        var vectors = new ObjectMapper().readTree(Path.of("../../../contracts/media/picture-channel-vectors.json").toFile());
        for (var vector : vectors) {
            var points = vector.get("controls");
            var mode = IntervalEasing.Mode.valueOf(vector.get("mode").asText());
            var easing = new IntervalEasing(mode, points.isEmpty() ? null : new IntervalEasing.Controls(
                    points.get(0).asInt(), points.get(1).asInt(), points.get(2).asInt(), points.get(3).asInt()));
            assertEquals(easing, IntervalEasing.parse(easing.canonical()));
            for (int i = 0; i < vector.get("phases").size(); i++) {
                String[] phase = vector.get("phases").get(i).asText().split("/");
                double t = Double.parseDouble(phase[0]) / (phase.length == 1 ? 1 : Double.parseDouble(phase[1]));
                assertEquals(vector.get("expected").get(i).asDouble(), easing.progress(t), 1e-10);
            }
        }
    }

    @Test
    void exactOffGridKeyAndUnwrappedTurnSurviveBothCodecs() {
        var start = MediaTime.parse("9/4");
        var rotation = new PictureChannel(PictureChannel.Property.ROTATION, List.of(
                new PictureChannel.Key(MediaTime.parse("7/90"), 170_000_000, IntervalEasing.LINEAR),
                new PictureChannel.Key(MediaTime.parse("119/90"), 530_000_000, IntervalEasing.LINEAR)));
        var bound = rotation.bind("picture", null, start);
        assertEquals(rotation, PictureChannel.read(bound, start));
        var animation = new PictureAnimation(List.of(rotation));
        assertEquals(animation, PictureAnimation.parseSamples(animation.samples()));
        assertThrows(IllegalArgumentException.class, () -> rotation.requireFits(MediaTime.parse("119/90"), VideoTransform.IDENTITY));
        assertThrows(IllegalArgumentException.class, () -> new PictureChannel(rotation.property(), List.of(rotation.keys().getFirst(), rotation.keys().getFirst())));
    }
}
