package com.example.platform.operation.application;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TransitionCompositionRecipeTest {
    @Test
    void loadsBothVersionedPresetsFromOneDataResource() {
        var presets = new TransitionCompositionRecipe(null, null, null).presets();
        assertEquals(2, presets.size());
        assertTrue(presets.stream().allMatch(p -> p.id().endsWith(".v1")));
        assertNotEquals(presets.get(0).defaults(), presets.get(1).defaults());
    }
}
