package com.example.platform.timeline.semantics.effect;

import java.util.Objects;

/** Outgoing interval. Controls are normalized integer millionths of time and progress. */
public record IntervalEasing(Mode mode, Controls controls) {
    public enum Mode { HOLD, LINEAR, SMOOTHSTEP, CUBIC_BEZIER }

    public record Controls(int x1, int y1, int x2, int y2) {
        public Controls {
            if (x1 < 0 || x2 > 1_000_000 || x1 > x2 || Math.min(y1, y2) < 0 || Math.max(y1, y2) > 1_000_000) {
                throw new IllegalArgumentException("Bezier controls require ordered X and bounded X/Y in millionths");
            }
        }
    }

    public static final IntervalEasing LINEAR = new IntervalEasing(Mode.LINEAR, null);

    public IntervalEasing {
        Objects.requireNonNull(mode);
        if ((mode == Mode.CUBIC_BEZIER) != (controls != null)) {
            throw new IllegalArgumentException("Only a cubic Bezier interval takes four control coordinates");
        }
    }

    public String canonical() {
        return controls == null ? mode.name() : mode.name() + ":" + controls.x1() + ":" + controls.y1()
                + ":" + controls.x2() + ":" + controls.y2();
    }

    public static IntervalEasing parse(String text) {
        var fields = text.split(":", -1);
        if (fields.length == 1) return new IntervalEasing(Mode.valueOf(text), null);
        if (fields.length != 5 || !fields[0].equals("CUBIC_BEZIER")) throw new IllegalArgumentException("Invalid interval easing");
        var easing = new IntervalEasing(Mode.CUBIC_BEZIER, new Controls(Integer.parseInt(fields[1]),
                Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4])));
        if (!easing.canonical().equals(text)) throw new IllegalArgumentException("Invalid Bezier control encoding");
        return easing;
    }

    public double progress(double elapsed) {
        if (elapsed <= 0) return 0;
        if (elapsed >= 1) return 1;
        return switch (mode) {
            case HOLD -> 0;
            case LINEAR -> elapsed;
            case SMOOTHSTEP -> elapsed * elapsed * (3 - 2 * elapsed);
            case CUBIC_BEZIER -> {
                double low = 0, high = 1;
                for (int i = 0; i < 56; i++) {
                    double middle = (low + high) / 2;
                    if (cubic(middle, controls.x1(), controls.x2()) < elapsed) low = middle;
                    else high = middle;
                }
                yield cubic((low + high) / 2, controls.y1(), controls.y2());
            }
        };
    }

    private static double cubic(double u, int a, int b) {
        double v = 1 - u;
        return u * (3 * v * (v * a + u * b) / 1_000_000 + u * u);
    }
}
