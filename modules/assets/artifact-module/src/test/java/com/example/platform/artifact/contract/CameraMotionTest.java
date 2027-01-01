package com.example.platform.artifact.contract;

import com.example.platform.artifact.contract.CameraMotion.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CameraMotionTest {
    private static final Point ORIGIN = new Point(0,0,0);
    private static final Rotation IDENTITY = new Rotation(0,0,0,1);
    private static final Setup SETUP = new Setup("stage", Scale.AUTHORED_METRIC, ORIGIN, IDENTITY,36,20.25,35);
    private static final CameraPin PIN = new CameraPin(UUID.fromString("e9d20bbf-e391-446f-a3da-140efa11697d"),1,"2".repeat(64));
    private static Motion rotation(Rotation a, Rotation b) {
        return new Motion("study",PIN,"2/1",List.of(),List.of(new Orientation("0",a),new Orientation("2/1",b)),List.of());
    }
    @Test void handlesHalfTurnsSignsAndWrap() {
        for(double sign:List.of(1.,-1.)) {
            var half=CameraMotion.sample(SETUP,rotation(IDENTITY,new Rotation(0,sign,0,0)),"1/1").orientation();
            assertEquals(Math.sqrt(.5),half.y(),1e-12);
            assertEquals(Math.sqrt(.5),half.w(),1e-12);
        }
        double a=Math.toRadians(170)/2;
        var wrap=rotation(new Rotation(0,Math.sin(a),0,Math.cos(a)),new Rotation(0,-Math.sin(a),0,Math.cos(a)));
        var mid=CameraMotion.sample(SETUP,wrap,"1/1").orientation();
        assertEquals(1,Math.abs(mid.y()),1e-12);
        assertEquals(0,mid.w(),1e-12);
    }
    @Test void clampsEachChannelToItsKeysInsideTheAuthoredDomain() {
        var motion=new Motion("study",PIN,"2/1",List.of(new Translation("1/7",ORIGIN),
                new Translation("3/7",new Point(4,-2,1))),List.of(),List.of(new Focal("1/7",50)));
        assertEquals(ORIGIN,CameraMotion.sample(SETUP,motion,"0").positionM());
        var v=CameraMotion.sample(SETUP,motion,"2/7");
        assertEquals(new Point(2,-1,.5),v.positionM());
        assertEquals(2*Math.toDegrees(Math.atan(.36)),v.horizontalFovDeg(),1e-12);
        assertEquals(50,v.focalMm());
        assertEquals(new Point(4,-2,1),CameraMotion.sample(SETUP,motion,"2/1").positionM());
        assertThrows(IllegalArgumentException.class,()->CameraMotion.sample(SETUP,motion,"20001/10000"));
        assertThrows(IllegalArgumentException.class,()->new Motion("study",PIN,"2/7",motion.translation(),List.of(),List.of()));
    }
    @Test void rejectsDuplicateEquivalentTimesAndDegenerateInputs() {
        assertThrows(IllegalArgumentException.class,()->new Rotation(0,0,0,0));
        assertThrows(IllegalArgumentException.class,()->new Point(0,Double.NaN,0));
        assertThrows(IllegalArgumentException.class,()->new Focal("1/7",0));
        assertThrows(IllegalArgumentException.class,()->new Motion("study",PIN,"2/1",List.of(),List.of(),
                List.of(new Focal("1/7",35),new Focal("2/14",60))));
        var fixed=CameraMotion.sample(SETUP,new Motion("study",PIN,"2/1",List.of(),List.of(),List.of()),"5/7");
        assertEquals(ORIGIN,fixed.positionM());assertEquals(IDENTITY,fixed.orientation());assertEquals(35,fixed.focalMm());
    }
}
