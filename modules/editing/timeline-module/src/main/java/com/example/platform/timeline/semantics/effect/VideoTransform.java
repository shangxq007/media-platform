package com.example.platform.timeline.semantics.effect;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Static crop, scale, clockwise rotation, position and opacity in composition space.
 * V1 positions the rotated bounds. V2 positions an authored pivot within the cropped picture.
 */
public record VideoTransform(
        int positionXMicros, int positionYMicros,
        int scaleXMicros, int scaleYMicros,
        int rotationMicroDegrees,
        int cropLeftMicros, int cropRightMicros, int cropTopMicros, int cropBottomMicros,
        int opacityMicros, @JsonInclude(JsonInclude.Include.NON_NULL) Pivot pivot) {

    public static final int UNIT = 1_000_000;
    public static final String FORMAT = "composition-transform-micro-v1";
    public static final String PIVOT_FORMAT = "composition-transform-micro-v2";
    private static final ObjectMapper WIRE = new ObjectMapper();

    /** Pivot in cropped source coordinates before reflection. */
    public record Pivot(int xMicros, int yMicros, boolean mirrorX, boolean mirrorY) {
        public Pivot {
            if (xMicros < 0 || xMicros > UNIT || yMicros < 0 || yMicros > UNIT) {
                throw new IllegalArgumentException("Pivot must be inside the cropped picture");
            }
        }

        /** Center minus the fixed pivot in square composition pixels, after scale, reflection and clockwise rotation. */
        public Offset centerOffset(double width, double height, double degrees) {
            double dx = (0.5 - xMicros / (double) UNIT) * width * (mirrorX ? -1 : 1);
            double dy = (0.5 - yMicros / (double) UNIT) * height * (mirrorY ? -1 : 1);
            double angle = StrictMath.toRadians(degrees);
            double cos = StrictMath.cos(angle), sin = StrictMath.sin(angle);
            return new Offset(cos * dx - sin * dy, sin * dx + cos * dy);
        }

        public static Pivot parseSamples(String samples) {
            String[] parts = samples.split("\\|", -1);
            if (parts.length == 4) {
                var pivot = new Pivot(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                        parts[2].equals("1"), parts[3].equals("1"));
                if (pivot.samples().equals(samples)) return pivot;
            }
            throw new IllegalArgumentException("Invalid encoded spatial pivot");
        }

        public String samples() {
            return xMicros + "|" + yMicros + "|" + (mirrorX ? "1" : "0") + "|" + (mirrorY ? "1" : "0");
        }
    }

    public record Offset(double x, double y) {}

    public VideoTransform(int x, int y, int sx, int sy, int rotation, int left, int right,
            int top, int bottom, int opacity) {
        this(x, y, sx, sy, rotation, left, right, top, bottom, opacity, null);
    }
    public static final VideoTransform IDENTITY = new VideoTransform(
            0, 0, UNIT, UNIT, 0, 0, UNIT, 0, UNIT, UNIT);

    public VideoTransform {
        if (positionXMicros < -16 * UNIT || positionXMicros > 16 * UNIT
                || positionYMicros < -16 * UNIT || positionYMicros > 16 * UNIT) {
            throw new IllegalArgumentException("Position must be within 16 composition dimensions");
        }
        if (scaleXMicros < 1 || scaleYMicros < 1 || scaleXMicros > 10 * UNIT || scaleYMicros > 10 * UNIT) {
            throw new IllegalArgumentException("Scale must be in (0,10]");
        }
        if (rotationMicroDegrees < -180 * UNIT || rotationMicroDegrees >= 180 * UNIT) {
            throw new IllegalArgumentException("Rotation must be in [-180,180) degrees");
        }
        if (cropLeftMicros < 0 || cropRightMicros > UNIT || cropTopMicros < 0 || cropBottomMicros > UNIT
                || cropLeftMicros >= cropRightMicros || cropTopMicros >= cropBottomMicros) {
            throw new IllegalArgumentException("Crop must be a nonempty source-relative rectangle");
        }
        if (opacityMicros < 0 || opacityMicros > UNIT) {
            throw new IllegalArgumentException("Opacity must be in [0,1]");
        }
    }

    @JsonProperty("format")
    public String format() {
        return pivot == null ? FORMAT : PIVOT_FORMAT;
    }

    public String identitySuffix() {
        return pivot == null ? "" : ":pivot:" + pivot.samples();
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static VideoTransform fromJson(JsonNode node) {
        boolean spatial = PIVOT_FORMAT.equals(node.path("format").textValue());
        if (!node.isObject() || node.size() != (spatial ? 12 : 11)
                || (!spatial && !FORMAT.equals(node.path("format").textValue()))) {
            throw new IllegalArgumentException("Unsupported composition transform format");
        }
        Pivot pivot = null;
        if (spatial) {
            JsonNode p = node.path("pivot");
            if (!p.isObject() || p.size() != 4 || !p.path("mirrorX").isBoolean() || !p.path("mirrorY").isBoolean()) {
                throw new IllegalArgumentException("Supply a pivot and both mirror flags");
            }
            pivot = new Pivot(integer(p, "xMicros"), integer(p, "yMicros"), p.get("mirrorX").booleanValue(),
                    p.get("mirrorY").booleanValue());
        }
        return new VideoTransform(integer(node, "positionXMicros"), integer(node, "positionYMicros"),
                integer(node, "scaleXMicros"), integer(node, "scaleYMicros"), integer(node, "rotationMicroDegrees"),
                integer(node, "cropLeftMicros"), integer(node, "cropRightMicros"), integer(node, "cropTopMicros"),
                integer(node, "cropBottomMicros"), integer(node, "opacityMicros"), pivot);
    }

    private static int integer(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException("Invalid fixed-point transform field: " + key);
        }
        return value.intValue();
    }

    public static VideoTransform fromParameters(Map<String, Object> parameters) {
        return fromJson(WIRE.valueToTree(parameters));
    }
}
