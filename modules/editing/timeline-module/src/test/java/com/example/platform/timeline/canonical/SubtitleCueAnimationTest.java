package com.example.platform.timeline.canonical;

import com.example.platform.shared.time.MediaTime;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SubtitleCueAnimationTest {
    private SubtitleCueAnimation animation(String in, String out) {
        return new SubtitleCueAnimation(SubtitleCueAnimation.FORMAT, SubtitleCueAnimation.Entrance.FADE_IN, in,
                SubtitleCueAnimation.Exit.FADE_OUT, out);
    }

    @Test void exactlyMeetingEdgesAreValidAndDoNotNarrowAnIntermediateProduct() {
        var meet = animation("2/6", "2/3");
        assertEquals("1/3", meet.entranceDuration());
        assertDoesNotThrow(() -> meet.requireInside(MediaTime.ofTicks(1, 1)));
        assertThrows(IllegalArgumentException.class, () -> meet.requireInside(MediaTime.parse("23/24")));
        var fractions = animation("1/9007199254740881", "1/9007199254740883");
        assertDoesNotThrow(() -> fractions.requireInside(MediaTime.ofTicks(1, 1)));
    }

    @Test void activeAndInactiveEdgesHaveDifferentWireShapes() {
        for (String value : List.of("0","0/1","-1/24")) {
            assertThrows(IllegalArgumentException.class, () -> animation(value,"1/3"));
        }
        assertThrows(IllegalArgumentException.class, () -> new SubtitleCueAnimation(SubtitleCueAnimation.FORMAT,
                SubtitleCueAnimation.Entrance.NONE,"1/3",SubtitleCueAnimation.Exit.NONE,null));
        assertFalse(new SubtitleCueAnimation(SubtitleCueAnimation.FORMAT,SubtitleCueAnimation.Entrance.NONE,null,
                SubtitleCueAnimation.Exit.NONE,null).active());
    }
}
