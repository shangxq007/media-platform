package com.example.platform.timeline.app;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TimelineRevisionLabelsJsonTest {

    @Test
    void normalizesAndDedupesLabels() {
        List<String> normalized = TimelineRevisionLabelsJson.normalize(
                List.of("  ai ", "ai", "review", "", "x".repeat(40)));
        assertEquals(3, normalized.size());
        assertTrue(normalized.contains("ai"));
        assertTrue(normalized.contains("review"));
        assertTrue(
                normalized.stream().allMatch(l -> l.length() <= TimelineRevisionLabelsJson.MAX_LABEL_LENGTH));
    }

    @Test
    void preservesWholeCharactersAndRejectsUnrepresentableLabels() {
        var labels = List.of("a".repeat(31) + "🎬", "🎬".repeat(16), "🎬".repeat(17));
        assertEquals(List.of("a".repeat(31), "🎬".repeat(16)),
                TimelineRevisionLabelsJson.parse(TimelineRevisionLabelsJson.toJson(labels)));
        assertThrows(IllegalArgumentException.class,
                () -> TimelineRevisionLabelsJson.toJson(List.of("x" + Character.MIN_HIGH_SURROGATE)));
        var escaped = java.util.stream.IntStream.range(0, 8).mapToObj(i -> i + "\"".repeat(31)).toList();
        assertThrows(IllegalArgumentException.class, () -> TimelineRevisionLabelsJson.toJson(escaped));
        assertEquals(List.of(), TimelineRevisionLabelsJson.parse("["));
    }

    @Test
    void roundTripsJson() {
        String json = TimelineRevisionLabelsJson.toJson(List.of("tag-a", "tag-b"));
        assertTrue(json != null && json.contains("tag-a"));
        assertEquals(List.of("tag-a", "tag-b"), TimelineRevisionLabelsJson.parse(json));
    }
}
