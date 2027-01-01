package com.example.platform.audit.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

final class AuditPayloadJson {
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private AuditPayloadJson() {}

    static java.util.Map<String, Object> read(String payload) {
        if (payload == null || payload.isBlank()) return java.util.Map.of();
        try {
            java.util.Map<String, Object> fields = MAPPER.readValue(payload,
                    new com.fasterxml.jackson.core.type.TypeReference<>() {});
            return fields == null ? java.util.Map.of() : fields;
        } catch (JsonProcessingException invalid) {
            return java.util.Map.of();
        }
    }
    static String toJson(Object value) { try { return MAPPER.writeValueAsString(value); } catch (JsonProcessingException e) { throw new IllegalStateException(e); } }
}
