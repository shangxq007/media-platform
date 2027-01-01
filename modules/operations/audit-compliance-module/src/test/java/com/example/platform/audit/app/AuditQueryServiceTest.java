package com.example.platform.audit.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.typedschema.jooq.generated.policy.tables.records.AuditRecordsRecord;
import static com.example.platform.typedschema.jooq.generated.policy.tables.AuditRecords.AUDIT_RECORDS;
import org.jooq.Condition;
import org.jooq.DSLContext;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ExtendWith(MockitoExtension.class)
class AuditQueryServiceTest {

    @Mock
    private DSLContext dsl;

    private AuditQueryService queryService;

    @BeforeEach
    void setUp() {
        queryService = new AuditQueryService(dsl);
    }

    @Test
    void findById_returnsDetail() {
        var row = new AuditRecordsRecord();
        row.setId("aud-1");
        row.setCreatedAt(java.time.LocalDateTime.parse("2026-05-26T10:00:00"));
        row.setPayload("{\"targetTenantId\":\"tenant-a\",\"result\":\"SUCCESS\",\"apiKey\":\"example\"}");
        when(dsl.fetchOptional(eq(AUDIT_RECORDS), any(Condition.class))).thenReturn(Optional.of(row));
        var result = queryService.findById("aud-1");

        assertTrue(result.isPresent());
        assertEquals("aud-1", result.get().id());
        assertEquals("2026-05-26T10:00:00Z", result.get().createdAt());
        assertNotNull(result.get().payload());
        assertEquals("[REDACTED]", result.get().payload().get("apiKey"));
    }

    @Test
    void findById_notFound_returnsEmpty() {
        when(dsl.fetchOptional(eq(AUDIT_RECORDS), any(Condition.class))).thenReturn(Optional.empty());

        var result = queryService.findById("nonexistent");

        assertTrue(result.isEmpty());
    }

    @Test
    void sanitizePayload_redactsSensitiveKeys() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetTenantId", "tenant-a");
        payload.put("result", "SUCCESS");
        payload.put("apiKey", "sk-secret-key");
        payload.put("signedUrl", "https://s3.amazonaws.com/bucket?X-Amz-Signature=abc");
        payload.put("nested", Map.of("password", "secret123", "safe", "value"));

        Map<String, Object> sanitized = AuditQueryService.sanitizePayload(payload);

        assertEquals("tenant-a", sanitized.get("targetTenantId"));
        assertEquals("SUCCESS", sanitized.get("result"));
        assertEquals("[REDACTED]", sanitized.get("apiKey"));
        assertEquals("[REDACTED]", sanitized.get("signedUrl"));
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) sanitized.get("nested");
        assertEquals("[REDACTED]", nested.get("password"));
        assertEquals("value", nested.get("safe"));
    }

    @Test
    void nestedListsMaskProviderAndStorageKeysWithoutAlteringTheStoredPayload() {
        var original = Map.<String, Object>of("rows", List.of(List.of(
                Map.of("provider", "internal", "storage_uri", "private", "safe", "kept"))));
        assertEquals(Map.of("rows", List.of(List.of(
                Map.of("provider", "[REDACTED]", "storage_uri", "[REDACTED]", "safe", "kept")))),
                AuditQueryService.sanitizePayload(original));
        assertTrue(original.toString().contains("private"));
    }
}
