package com.example.platform.web.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PortraitCompositionControllerTest {
    @Test
    void acceptsOnlyExactIntegersAndRejectsAmbiguousOrUnknownFields() {
        String body = """
                {"recipe":"portrait-blurred-background.v1","blurRadiusPixels":8,"foregroundScaleMicros":750000}
                """;
        assertEquals(8, PortraitCompositionController.decode(body).blurRadiusPixels());
        assertThrows(IllegalArgumentException.class,
                () -> PortraitCompositionController.decode(body.replace(":8", ":8.5")));
        assertThrows(IllegalArgumentException.class,
                () -> PortraitCompositionController.decode(body.replace(":8", ":\"8\"")));
        assertThrows(IllegalArgumentException.class,
                () -> PortraitCompositionController.decode(body.replace(":8", ":8,\"blurRadiusPixels\":7")));
        assertThrows(IllegalArgumentException.class,
                () -> PortraitCompositionController.decode(body.replace("blurRadiusPixels", "radius")));
    }
}
