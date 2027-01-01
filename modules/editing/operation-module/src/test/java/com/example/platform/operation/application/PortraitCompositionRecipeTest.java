package com.example.platform.operation.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import org.junit.jupiter.api.Test;

class PortraitCompositionRecipeTest {
    @Test
    void separatesCenteredCoverFromAnUndistortedMovableForeground() {
        var aspect = new CompositionAspectRatio(16, 9);
        var fit = PortraitCompositionRecipe.geometry(aspect, 0, 0, 1_000_000);
        var moved = PortraitCompositionRecipe.geometry(aspect, 30_000, -100_000, 750_000);
        assertEquals(fit.background(), moved.background());
        assertEquals(new VideoTransform(0, 0, 1_000_000, 1_000_000, 0, 341_797, 658_203,
                0, 1_000_000, 1_000_000), fit.background());
        assertEquals(new VideoTransform(155_000, 281_347, 750_000, 237_305, 0, 0, 1_000_000,
                0, 1_000_000, 1_000_000), moved.foreground());
    }

    @Test
    void rejectsUnknownVersionsBeforeReadingTheBase() {
        var recipe = new PortraitCompositionRecipe(null, null, null, null);
        var request = new PortraitCompositionRecipe.Request("portrait-blurred-background.v999",
                null, "10000000-0000-4000-8000-000000000000", "clip", 8, 0, 0, 1_000_000);
        assertThrows(IllegalArgumentException.class, () -> recipe.preview("t", "p", "r", null, request));
    }
}
