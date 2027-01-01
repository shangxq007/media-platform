package com.example.platform.operation.batch;

import com.example.platform.shared.time.MediaTime;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DetectedSplitFramePairTest {
    @Test
    void selectsTheBoundaryByPlaybackOrderAndChecksExactSourceTime() {
        var forward = pair("1/12288", "1/12", "19456", "18944", "19456");
        var reverse = pair("1/12288", "1/12", "19456", "19456", "18944");
        var matching = MediaTime.ofRational(3, 2);
        var adjacent = MediaTime.ofRational(37, 24);

        assertTrue(forward.matchesSourceBoundary(matching, false));
        assertTrue(reverse.matchesSourceBoundary(matching, true));
        assertFalse(forward.matchesSourceBoundary(matching, true));
        assertFalse(reverse.matchesSourceBoundary(matching, false));
        assertFalse(forward.matchesSourceBoundary(adjacent, false));
        assertFalse(reverse.matchesSourceBoundary(adjacent, true));
    }

    @Test
    void preservesSignedPtsAndResolvesAnOriginWiderThanMediaTime() {
        var signed = pair("1/2", "-2/1", "-3", "-4", "-3");
        assertTrue(signed.matchesSourceBoundary(MediaTime.ofRational(1, 2), false));

        var pts = new BigInteger("9007199254740993");
        var tickNumerator = new BigInteger("9007199254740991");
        var origin = pts.multiply(tickNumerator).subtract(BigInteger.ONE).divide(BigInteger.TWO) + "/1";
        var wide = pair(tickNumerator + "/2", origin, pts.toString(), pts.subtract(BigInteger.ONE).toString(), pts.toString());
        assertTrue(wide.matchesSourceBoundary(MediaTime.ofRational(1, 2), false));

        var subJsPrecision = pair("1/9007199254740993", "-1/2", "9007199254740992",
                "9007199254740991", "9007199254740992");
        assertFalse(subJsPrecision.matchesSourceBoundary(MediaTime.ofRational(3, 2), false));
    }

    private static DetectedSplitFramePair pair(String tick, String origin, String boundary, String before, String after) {
        return new DetectedSplitFramePair(DetectedSplitFramePair.FORMAT, "a", "f".repeat(64), "a:s0",
                "0/1", "4/1", origin, tick, boundary, before, after);
    }
}
