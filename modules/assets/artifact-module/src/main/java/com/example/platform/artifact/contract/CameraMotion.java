package com.example.platform.artifact.contract;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.List;
import java.util.UUID;

/** The authored camera is a rigid transform from camera to frame. Columns are right, up, back. */
public final class CameraMotion {
    private CameraMotion() {}
    public static final String EVALUATOR = "perspective-camera.v1";
    public static final String CONVENTION = "rhs-y-up-minus-z-forward.camera-to-frame.column-vector.T*R.metres.v1";
    public enum Scale { AUTHORED_METRIC, UNKNOWN_PHYSICAL_SCALE }
    public record CameraPin(UUID assetId, int version, String contentDigest) {
        public CameraPin {
            require(assetId != null && version > 0 && contentDigest != null && contentDigest.matches("[0-9a-f]{64}"),
                    "pin requires assetId, positive version and SHA-256");
        }
    }
    public record Point(@JsonProperty(required=true) double x, @JsonProperty(required=true) double y,
                        @JsonProperty(required=true) double z) {
        public Point {
            require(finite(x,y,z) && Math.max(Math.abs(x),Math.max(Math.abs(y),Math.abs(z))) <= 1e9,
                    "position must be finite and within one billion frame metres");
        }
        Point blend(Point b,double u) {
            return new Point(lerp(x,b.x,u),lerp(y,b.y,u),lerp(z,b.z,u));
        }
    }
    public record Rotation(@JsonProperty(required=true) double x, @JsonProperty(required=true) double y,
                           @JsonProperty(required=true) double z, @JsonProperty(required=true) double w) {
        public Rotation {
            double norm = Math.hypot(Math.hypot(x,y),Math.hypot(z,w));
            require(finite(x,y,z,w,norm) && norm >= 1e-12, "orientation needs a finite, nonzero XYZW quaternion");
        }
        Rotation unit() {
            double n=Math.hypot(Math.hypot(x,y),Math.hypot(z,w));
            // At a half turn choose the first positive component in W,X,Y,Z order.
            double leading=w!=0?w:x!=0?x:y!=0?y:z;
            n=Math.copySign(n,leading);
            return new Rotation(x/n,y/n,z/n,w/n);
        }
        Rotation blend(Rotation other,double u) {
            Rotation a=unit(), b=other.unit();
            double dot=a.x*b.x+a.y*b.y+a.z*b.z+a.w*b.w;
            double sign=dot<0?-1:1;
            double cosine=Math.min(1,Math.abs(dot));
            double left=1-u, right=u;
            if (cosine<0.9999995) {
                double theta=StrictMath.acos(cosine);
                left=StrictMath.sin((1-u)*theta)/StrictMath.sin(theta);
                right=StrictMath.sin(u*theta)/StrictMath.sin(theta);
            }
            right*=sign;
            return new Rotation(left*a.x+right*b.x,left*a.y+right*b.y,left*a.z+right*b.z,left*a.w+right*b.w).unit();
        }
    }
    public record Setup(String frameId, Scale scale, Point positionM, Rotation orientation,
                        @JsonProperty(required=true) double gateWidthMm, @JsonProperty(required=true) double gateHeightMm,
                        @JsonProperty(required=true) double focalMm) {
        public Setup {
            require(frameId!=null && frameId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"),"frameId is required");
            require(scale!=null,"scale is required");
            require(positionM!=null,"positionM is required");
            require(orientation!=null,"orientation is required");
            optical(gateWidthMm,"gateWidthMm");
            optical(gateHeightMm,"gateHeightMm");
            optical(focalMm,"focalMm");
        }
    }
    public sealed interface Key permits Translation,Orientation,Focal {
        String time();
    }
    public record Translation(String time, Point value) implements Key {
        public Translation { time=clock(time,"translation.time").toString();require(value!=null,"translation.value is required"); }
    }
    public record Orientation(String time, Rotation value) implements Key {
        public Orientation { time=clock(time,"orientation.time").toString();require(value!=null,"orientation.value is required"); }
    }
    public record Focal(String time,@JsonProperty(required=true) double value) implements Key {
        public Focal { time=clock(time,"focal.time").toString();optical(value,"focal.value"); }
    }
    public record Motion(String shotId, CameraPin setup, String duration, List<Translation> translation,
                         List<Orientation> orientation, List<Focal> focal) {
        public Motion {
            require(shotId!=null && shotId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"),"shotId is required");
            require(setup!=null,"setup pin is required");
            MediaTime end=clock(duration,"duration");
            require(end.isGreaterThan(MediaTime.ZERO),"duration must be positive");
            duration=end.toString();
            translation=keys(translation,end,"translation");
            orientation=keys(orientation,end,"orientation");
            focal=keys(focal,end,"focal");
        }
    }
    public record CameraSample(String time, Point positionM, Rotation orientation, double focalMm,
                         double horizontalFovDeg, double verticalFovDeg) {}
    public static CameraSample sample(Setup setup,Motion motion,String time) {
        MediaTime t=clock(time,"time");
        require(!t.isGreaterThan(MediaTime.parse(motion.duration)),"time exceeds shot duration");
        Point p=setup.positionM;
        Rotation q=setup.orientation().unit();
        double f=setup.focalMm;
        if (!motion.translation.isEmpty()) {
            Bracket b=bracket(motion.translation,t);
            p=motion.translation.get(b.lo).value.blend(motion.translation.get(b.hi).value,b.u);
        }
        if (!motion.orientation.isEmpty()) {
            Bracket b=bracket(motion.orientation,t);
            q=motion.orientation.get(b.lo).value.blend(motion.orientation.get(b.hi).value,b.u);
        }
        if (!motion.focal.isEmpty()) {
            Bracket b=bracket(motion.focal,t);
            f=lerp(motion.focal.get(b.lo).value,motion.focal.get(b.hi).value,b.u);
        }
        return new CameraSample(t.toString(),p,q,f,fov(setup.gateWidthMm,f),fov(setup.gateHeightMm,f));
    }
    private record Bracket(int lo,int hi,double u) {}
    private static Bracket bracket(List<? extends Key> keys, MediaTime time) {
        int lo=0,hi=keys.size();
        while(lo<hi) {
            int mid=(lo+hi)>>>1;
            if(MediaTime.parse(keys.get(mid).time()).compareTo(time)<0) lo=mid+1; else hi=mid;
        }
        if(lo==keys.size()) return new Bracket(lo-1,lo-1,0);
        MediaTime b=MediaTime.parse(keys.get(lo).time());
        if(lo==0 || b.equals(time)) return new Bracket(lo,lo,0);
        MediaTime a=MediaTime.parse(keys.get(lo-1).time());
        BigInteger elapsed=difference(time,a).multiply(BigInteger.valueOf(b.timeScale()));
        BigInteger span=difference(b,a).multiply(BigInteger.valueOf(time.timeScale()));
        return new Bracket(lo-1,lo,new BigDecimal(elapsed).divide(new BigDecimal(span),MathContext.DECIMAL128).doubleValue());
    }
    private static BigInteger difference(MediaTime b,MediaTime a) {
        return BigInteger.valueOf(b.ticks()).multiply(BigInteger.valueOf(a.timeScale()))
                .subtract(BigInteger.valueOf(a.ticks()).multiply(BigInteger.valueOf(b.timeScale())));
    }
    private static <T extends Key> List<T> keys(List<T> values,MediaTime end,String field) {
        require(values!=null && values.size()<=2048,field+" must be an array of at most 2048 keys");
        MediaTime previous=null;
        for(int i=0;i<values.size();i++) {
            require(values.get(i)!=null,field+"["+i+"] is required");
            MediaTime time=MediaTime.parse(values.get(i).time());
            require((previous==null || time.isGreaterThan(previous)) && !time.isGreaterThan(end),
                    field+"["+i+"].time must increase strictly and fit the shot duration");
            previous=time;
        }
        return List.copyOf(values);
    }
    public static MediaTime clock(String text,String field) {
        require(text!=null && text.matches("0|[0-9]{1,18}/[1-9][0-9]{0,17}"),field+" must be nonnegative rational seconds");
        return MediaTime.parse(text);
    }
    private static void optical(double value,String field) {
        require(Double.isFinite(value) && value>=0.001 && value<=10000,field+" must be in [0.001,10000] mm");
    }
    private static double lerp(double a,double b,double u) { return a+(b-a)*u; }
    private static double fov(double gate,double focal) { return StrictMath.toDegrees(2*StrictMath.atan(gate/(2*focal))); }
    private static boolean finite(double... values) {
        for(double v:values) if(!Double.isFinite(v)) return false;
        return true;
    }
    private static void require(boolean valid,String message) { if(!valid) throw new IllegalArgumentException(message); }
}
