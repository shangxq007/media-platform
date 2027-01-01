package com.example.platform.web.render;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CreativeControlTest {
    @Test
    void onlyNamedDecisionsAndTextIdentities() {
        String wire = """
                {"action":"APPROVE","planDigest":"plan","stepId":"step","releaseId":"release"}
                """;
        assertEquals(com.example.platform.creative.CreativeProcess.Action.APPROVE,
                CreativeProcessController.decodeControl(wire).action());
        for (String invalid : java.util.List.of("null", "3", "\"3\"", "true", "\" APPROVE \"")) {
            assertThrows(IllegalArgumentException.class, () ->
                    CreativeProcessController.decodeControl(wire.replace("\"APPROVE\"", invalid)));
        }
        for (String field : java.util.List.of("plan", "step", "release")) {
            assertThrows(IllegalArgumentException.class, () ->
                    CreativeProcessController.decodeControl(wire.replace("\"" + field + "\"", "7")));
        }
        assertThrows(IllegalArgumentException.class, () -> CreativeProcessController.decodeControl("null"));
    }
}
