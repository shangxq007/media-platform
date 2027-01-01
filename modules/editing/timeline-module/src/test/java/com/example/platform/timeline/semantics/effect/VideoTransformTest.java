package com.example.platform.timeline.semantics.effect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class VideoTransformTest {
    @Test
    void persistedPivotRoundTripsWithoutLosingEitherReflection() {
        for (boolean horizontal : new boolean[]{false, true}) {
            for (boolean vertical : new boolean[]{false, true}) {
                var pivot = new VideoTransform.Pivot(321_000, 678_900, horizontal, vertical);
                assertEquals(pivot, VideoTransform.Pivot.parseSamples(pivot.samples()));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> VideoTransform.Pivot.parseSamples("2|3|2|0"));
    }

    @Test
    void identityPreservesFullCanvasLayout() {
        assertEquals(0, VideoTransform.IDENTITY.positionXMicros());
        assertEquals(VideoTransform.UNIT, VideoTransform.IDENTITY.scaleXMicros());
        assertEquals(VideoTransform.UNIT, VideoTransform.IDENTITY.opacityMicros());
    }

    @Test
    void invalidScaleCropAndOpacityFailClosed() {
        assertThrows(IllegalArgumentException.class,
                () -> new VideoTransform(0, 0, 0, 1_000_000, 0, 0, 1_000_000, 0, 1_000_000, 1_000_000));
        assertThrows(IllegalArgumentException.class,
                () -> new VideoTransform(0, 0, 1_000_000, 1_000_000, 0, 500_000, 500_000, 0, 1_000_000, 1_000_000));
        assertThrows(IllegalArgumentException.class,
                () -> new VideoTransform(0, 0, 1_000_000, 1_000_000, 0, 0, 1_000_000, 0, 1_000_000, 1_100_000));
    }

    @Test
    void negativePositionAndNonRightAngleAreValid() {
        VideoTransform transform = new VideoTransform(-125_000, -83_333, 500_000, 500_000, 33_000_000, 200_000, 800_000, 100_000, 900_000, 400_000);
        assertEquals(-125_000, transform.positionXMicros());
        assertEquals(33_000_000, transform.rotationMicroDegrees());
    }
    @Test
    void referenceVectorsRoundTripWithStableLegacyShapeAndPivotGeometry() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var vectors = json.readTree(java.nio.file.Path.of("../../../contracts/media/spatial-reference-vectors.json").toFile());
        for (var v : vectors) {
            var t = json.treeToValue(v.get("transform"), VideoTransform.class);
            assertEquals(v.get("transform"), json.valueToTree(t));
            double w = v.get("width").asDouble(), h = v.get("height").asDouble(), zoom = v.get("zoom").asDouble();
            double dw = w * t.scaleXMicros() / VideoTransform.UNIT * zoom;
            double dh = h * t.scaleYMicros() / VideoTransform.UNIT * zoom;
            double angle = t.rotationMicroDegrees() / (double) VideoTransform.UNIT;
            double c = Math.cos(Math.toRadians(angle)), sin = Math.sin(Math.toRadians(angle));
            var p = t.pivot();
            var offset = p != null ? p.centerOffset(dw, dh, angle) : new VideoTransform.Offset(
                    (Math.abs(c * dw) + Math.abs(sin * dh)) / 2, (Math.abs(sin * dw) + Math.abs(c * dh)) / 2);
            double x = (v.get("u").asDouble() - .5) * dw * (p != null && p.mirrorX() ? -1 : 1);
            double y = (v.get("v").asDouble() - .5) * dh * (p != null && p.mirrorY() ? -1 : 1);
            assertEquals(v.get("x").asDouble(), w * t.positionXMicros() / VideoTransform.UNIT + offset.x() + c*x - sin*y, 1e-8);
            assertEquals(v.get("y").asDouble(), h * t.positionYMicros() / VideoTransform.UNIT + offset.y() + sin*x + c*y, 1e-8);
        }
    }
}
