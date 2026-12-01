package com.example.platform.config.render;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Label;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ShotLabelModelTrialTest {
    @Test
    void mapsAbstentionDistinctlyFromOtherAndRejectsInvalidOutput() {
        var insufficient = ShotLabelModelTrial.prediction("""
                {"classification":"INSUFFICIENT_EVIDENCE","reason":"The frame is uniform gray."}
                """);
        assertNull(insufficient.label());
        assertEquals(ShotLabelModelTrial.Outcome.INSUFFICIENT_EVIDENCE, insufficient.outcome());
        assertEquals(Label.OTHER, ShotLabelModelTrial.prediction("""
                {"classification":"OTHER","reason":"The foreground shows a building interior."}
                """).label());
        for (String invalid : new String[] {
                "{}", "{\"classification\":\"PERSON\",\"reason\":\"A person.\"}",
                "{\"classification\":\"OTHER\",\"reason\":\" \"}",
                "{\"classification\":\"OTHER\",\"reason\":\"A street.\"} {}",
                "{\"classification\":\"OTHER\",\"classification\":\"INTERVIEW\",\"reason\":\"A street.\"}",
        }) {
            assertEquals(ShotLabelModelTrial.Failure.INVALID_MODEL_OUTPUT,
                    assertThrows(ShotLabelModelTrial.Rejected.class, () -> ShotLabelModelTrial.prediction(invalid)).failure);
        }
    }

    @Test
    void neverDispatchesNonFixturePixelsEvenAtAnAllowedPts() {
        byte[] unapproved = {9, 8, 7};
        String digest = HexFormat.of().formatHex(ShotRepresentativeFrames.sha256(unapproved));
        var evidence = new ShotRepresentativeFrames.Evidence("p", "r", "hash", "t", "c", "m", "a",
                "8e1f941f8df760045166756b96cca9a0b5d0bbf4e3177c4bd8c1981193cf65b7", "a:s0",
                "0/1", "3/1", "3/2", "3/2", "18432", "1/12288", digest);
        var frame = new ShotRepresentativeFrames.Frame("3/2", "3/2", unapproved, evidence);
        assertEquals(ShotLabelModelTrial.Failure.NOT_PERMITTED,
                assertThrows(ShotLabelModelTrial.Rejected.class, () -> ShotLabelModelTrial.verifyDispatch(frame, digest)).failure);
    }

    @Test
    void requestContainsOnlyModelControlsPromptAndPixelsAndRequiresExactModel() throws Exception {
        var request = ShotLabelModelTrial.request(new byte[]{1, 2, 3});
        assertEquals(Set.of("model", "prompt", "images", "stream", "format", "options"), request.keySet());
        var wire = new ObjectMapper().valueToTree(request);
        var properties = wire.at("/format/properties").fieldNames();
        assertEquals("classification", properties.next());
        assertEquals("reason", properties.next());
        assertFalse(properties.hasNext());
        assertEquals(160, wire.at("/format/properties/reason/maxLength").asInt());
        var tags = new ObjectMapper().readTree("""
                {"models":[{"name":"qwen2.5vl:3b","digest":"sha256:expected"}]}
                """);
        assertDoesNotThrow(() -> ShotLabelModelTrial.verifyModel(tags, "sha256:expected"));
        assertThrows(ShotLabelModelTrial.Rejected.class, () -> ShotLabelModelTrial.verifyModel(tags, "sha256:wrong"));
    }
}
