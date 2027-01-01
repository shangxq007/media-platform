package com.example.platform.creative;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Stable bytes for local grants, review digests and private package files. No run storage format. */
public final class ReviewedContent {
    private ReviewedContent() {}

    private static final ObjectMapper JSON = JsonMapper.builder()
            .findAndAddModules()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .disable(MapperFeature.AUTO_DETECT_IS_GETTERS)
            .build();

    static JsonNode value(Object data) {
        try {
            return JSON.readTree(JSON.writeValueAsBytes(data));
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("Invalid reviewed content", invalid);
        }
    }

    static <T> T decode(JsonNode field, Class<T> type) {
        return JSON.convertValue(field, type);
    }

    static java.util.Map<String, Object> fields(JsonNode value) {
        return JSON.convertValue(value, new com.fasterxml.jackson.core.type.TypeReference<>() {});
    }

    public static ObjectReader reader(Class<?> type) {
        return JSON.readerFor(type);
    }

    public static String fingerprint(Object content) {
        try {
            return digest(JSON.writeValueAsString(content));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid reviewed content", invalid);
        }
    }

    public static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
