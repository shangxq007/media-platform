package com.example.platform.timeline.semantics.effect;

import com.example.platform.timeline.canonicalmodel.TimelineClipEffect;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Source-space shape and discrete blend settings owned by one picture placement. */
public record PictureLayer(Mask mask, Blend blend) {
    public static final String EFFECT_KEY = "video.picture-layer.v1";
    public static final PictureLayer NORMAL = new PictureLayer(null, Blend.NORMAL);
    public enum Blend { NORMAL, MULTIPLY, SCREEN }
    public enum Shape { RECTANGLE, ELLIPSE }
    public static String owner(String clipId) { return "picture-layer-" + clipId; }

    public PictureLayer { Objects.requireNonNull(blend); }

    public record Mask(Shape shape, int centerXMicros, int centerYMicros, int widthMicros, int heightMicros,
                       long angleMicroDegrees, int featherMicros, boolean inverted) {
        public Mask {
            Objects.requireNonNull(shape);
            if (Math.abs((long)centerXMicros) > 16_000_000 || Math.abs((long)centerYMicros) > 16_000_000
                    || widthMicros < 1 || widthMicros > 16_000_000 || heightMicros < 1 || heightMicros > 16_000_000
                    || angleMicroDegrees < -3_600_000_000L || angleMicroDegrees > 3_600_000_000L
                    || featherMicros < 0 || featherMicros > 500_000) throw new IllegalArgumentException("Source mask geometry outside supported bounds");
        }

        public Map<String,Object> parameters() {
            return Map.of("shape",shape.name(),"centerXMicros",centerXMicros,"centerYMicros",centerYMicros,
                    "widthMicros",widthMicros,"heightMicros",heightMicros,"angleMicroDegrees",angleMicroDegrees,
                    "featherMicros",featherMicros,"inverted",inverted);
        }
        public static Mask read(Map<?,?> p) {
            if (!p.keySet().equals(Set.of("shape","centerXMicros","centerYMicros","widthMicros","heightMicros",
                    "angleMicroDegrees","featherMicros","inverted")) || !(p.get("inverted") instanceof Boolean inv))
                throw new IllegalArgumentException("Supply the complete static source mask and inversion");
            try {
                return new Mask(Shape.valueOf(String.valueOf(p.get("shape"))), integer(p,"centerXMicros").intValueExact(),
                    integer(p,"centerYMicros").intValueExact(),integer(p,"widthMicros").intValueExact(),integer(p,"heightMicros").intValueExact(),
                    integer(p,"angleMicroDegrees").longValueExact(),integer(p,"featherMicros").intValueExact(),inv);
            } catch (ArithmeticException invalid) {
                throw new IllegalArgumentException("Source mask values require bounded integer units", invalid);
            }
        }
        private static BigDecimal integer(Map<?,?> p,String name) {
            if (!(p.get(name) instanceof Number n)) throw new IllegalArgumentException(name + " requires integer units");
            return new BigDecimal(n.toString());
        }
        public String samples() {
            return String.join(":",shape.name(),Integer.toString(centerXMicros),Integer.toString(centerYMicros),
                    Integer.toString(widthMicros),Integer.toString(heightMicros),Long.toString(angleMicroDegrees),
                    Integer.toString(featherMicros),inverted ? "1":"0");
        }
    }

    public Map<String,Object> parameters() {
        return mask == null ? Map.of("blend",blend.name()) : Map.of("blend",blend.name(),"mask",mask.parameters());
    }
    public static PictureLayer read(Map<String,Object> p) {
        if (!p.keySet().equals(Set.of("blend")) && !p.keySet().equals(Set.of("blend","mask"))) throw new IllegalArgumentException("Invalid picture layer fields");
        Mask mask = null;
        if (p.containsKey("mask")) {
            if (!(p.get("mask") instanceof Map<?,?> fields)) throw new IllegalArgumentException("Invalid source mask");
            mask = Mask.read(fields);
        }
        return new PictureLayer(mask,Blend.valueOf(String.valueOf(p.get("blend"))));
    }
    public static PictureLayer forEffects(List<TimelineClipEffect> effects) {
        return effects.stream().filter(e -> EFFECT_KEY.equals(e.effectKey())).findFirst().map(e -> read(e.parameters())).orElse(NORMAL);
    }
    public String samples() { return blend.name() + (mask == null ? "" : ":" + mask.samples()); }
    public static PictureLayer parseSamples(String token) {
        var f=token.split(":",-1);
        if (f.length!=1 && f.length!=9) throw new IllegalArgumentException("Invalid picture layer");
        var mask=f.length==1 ? null : new Mask(Shape.valueOf(f[1]),Integer.parseInt(f[2]),Integer.parseInt(f[3]),
                Integer.parseInt(f[4]),Integer.parseInt(f[5]),Long.parseLong(f[6]),Integer.parseInt(f[7]),f[8].equals("1"));
        var layer=new PictureLayer(mask,Blend.valueOf(f[0]));
        if (!layer.samples().equals(token)) throw new IllegalArgumentException("Noncanonical picture layer");
        return layer;
    }
}
