package com.example.platform.timeline.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.List;

/** Normalizes and serializes revision label arrays stored in {@code labels_json}. */
public final class TimelineRevisionLabelsJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private static final int MAX_JSON_LENGTH = 512;
    static final int MAX_LABELS = 8;
    static final int MAX_LABEL_LENGTH = 32;

    private TimelineRevisionLabelsJson() {}

    public static List<String> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> raw = MAPPER.readValue(json, STRING_LIST);
            return normalize(raw);
        } catch (Exception e) {
            return List.of();
        }
    }

    public static String toJson(List<String> labels) {
        List<String> normalized = normalize(labels);
        if (normalized.isEmpty()) {
            return null;
        }
        try {
            String encoded = MAPPER.writeValueAsString(normalized);
            if (encoded.codePointCount(0, encoded.length()) > MAX_JSON_LENGTH) {
                throw new IllegalArgumentException("Encoded revision labels exceed the storage limit");
            }
            return encoded;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot encode revision labels", e);
        }
    }

    public static List<String> normalize(List<String> labels) {
        if (labels == null || labels.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String label : labels) {
            if (label == null) {
                continue;
            }
            String trimmed = label.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            seen.add(truncate(trimmed, MAX_LABEL_LENGTH));
            if (seen.size() >= MAX_LABELS) {
                break;
            }
        }
        return List.copyOf(seen);
    }

    // Preserve the existing UTF-16 limit without splitting a supplementary character.
    static String truncate(String value, int limit) {
        int end = Math.min(limit, value.length());
        if (end > 0 && end < value.length() && Character.isSurrogatePair(
                value.charAt(end - 1), value.charAt(end))) {
            end--;
        }
        String bounded = value.substring(0, end);
        if (bounded.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("Invalid Unicode in revision annotation");
        }
        return bounded;
    }
}
