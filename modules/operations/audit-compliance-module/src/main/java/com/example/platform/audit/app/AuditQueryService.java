package com.example.platform.audit.app;

import com.example.platform.audit.api.dto.AuditRecordDetail;
import com.example.platform.audit.api.dto.AuditRecordPage;
import com.example.platform.audit.api.dto.AuditRecordQuery;
import com.example.platform.audit.api.dto.AuditRecordSummary;
import com.example.platform.typedschema.jooq.generated.policy.tables.records.AuditRecordsRecord;
import com.example.platform.shared.web.TenantContext;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.example.platform.typedschema.jooq.generated.policy.tables.AuditRecords.AUDIT_RECORDS;

@Service
public class AuditQueryService {
    private final DSLContext dsl;

    public AuditQueryService(DSLContext dsl) {
        this.dsl = dsl;
    }

    static Condition visibleScope() {
        String tenant = TenantContext.get();
        return tenant == null || tenant.isBlank() ? DSL.falseCondition()
                : AUDIT_RECORDS.EVENT_TENANT.eq(tenant).and(AUDIT_RECORDS.EVENT_SCOPE.eq("TENANT"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuditRecordPage query(AuditRecordQuery query) {
        var where = filters(query);
        long total = dsl.select(DSL.count().cast(Long.class)).from(AUDIT_RECORDS)
                .where(where).fetchSingle().value1();
        long offset = (long) query.page() * query.size();
        return new AuditRecordPage(offset >= total ? List.of() : summaries(where, offset, query.size()),
                query.page(), query.size(), total);
    }

    public Optional<AuditRecordDetail> findById(String id) {
        return dsl.fetchOptional(AUDIT_RECORDS, visibleScope().and(AUDIT_RECORDS.ID.eq(id)))
                .map(row -> new AuditRecordDetail(row.getId(), timestamp(row), row.getCategory(), row.getAction(),
                        row.getActorType(), row.getActorId(), row.getResourceType(), row.getResourceId(),
                        sanitizePayload(AuditPayloadJson.read(row.getPayload()))));
    }

    public List<AuditRecordSummary> exportRecords(AuditRecordQuery query, int limit) {
        return summaries(filters(query), 0, Math.clamp(limit, 1, 1000));
    }

    private List<AuditRecordSummary> summaries(Condition where, long offset, int limit) {
        return dsl.selectFrom(AUDIT_RECORDS).where(where)
                .orderBy(AUDIT_RECORDS.CREATED_AT.desc(), AUDIT_RECORDS.ID.asc())
                .limit(limit).offset(offset).fetch(row -> {
                    var payload = AuditPayloadJson.read(row.getPayload());
                    return new AuditRecordSummary(row.getId(), timestamp(row), row.getCategory(), row.getAction(),
                            row.getActorType(), row.getActorId(), row.getResourceType(), row.getResourceId(),
                            field(payload, "targetTenantId"), field(payload, "result"),
                            field(payload, "requestId"), field(payload, "traceId"));
                });
    }

    private static String timestamp(AuditRecordsRecord row) {
        return row.getCreatedAt().toInstant(ZoneOffset.UTC).toString();
    }

    private static String field(Map<String, Object> payload, String key) {
        return payload.get(key) instanceof String value ? value : null;
    }

    private static Condition filters(AuditRecordQuery query) {
        var a = AUDIT_RECORDS;
        Condition where = visibleScope();
        if (query.category() != null) where = where.and(a.CATEGORY.eq(parseCategory(query.category()).name()));
        if (query.action() != null) where = where.and(a.ACTION.eq(query.action()));
        if (query.actorType() != null) where = where.and(a.ACTOR_TYPE.eq(query.actorType()));
        if (query.actorId() != null) where = where.and(a.ACTOR_ID.eq(query.actorId()));
        if (query.resourceType() != null) where = where.and(a.RESOURCE_TYPE.eq(query.resourceType()));
        if (query.resourceId() != null) where = where.and(a.RESOURCE_ID.eq(query.resourceId()));
        if (query.from() != null) where = where.and(a.CREATED_AT.ge(bound(query.from())));
        if (query.to() != null) where = where.and(a.CREATED_AT.le(bound(query.to())));
        if (query.targetTenantId() != null || query.result() != null) {
            // Historical payloads are nullable text. A malformed row has no searchable JSON fields.
            Field<JSONB> payload = DSL.when(DSL.function(DSL.name("pg_input_is_valid"), Boolean.class,
                    a.PAYLOAD, DSL.inline("jsonb")), a.PAYLOAD.cast(JSONB.class));
            if (query.targetTenantId() != null)
                where = where.and(DSL.jsonbGetAttributeAsText(payload, "targetTenantId").eq(query.targetTenantId()));
            if (query.result() != null)
                where = where.and(DSL.jsonbGetAttributeAsText(payload, "result").eq(query.result()));
        }
        return where;
    }

    private static LocalDateTime bound(String input) {
        try {
            var time = DateTimeFormatter.ISO_DATE_TIME.parseBest(input, OffsetDateTime::from, LocalDateTime::from);
            return time instanceof OffsetDateTime offset
                    ? LocalDateTime.ofInstant(offset.toInstant(), ZoneOffset.UTC) : LocalDateTime.from(time);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("Invalid audit time bound");
        }
    }

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "authorization", "cookie", "token", "accesstoken", "refreshtoken", "apikey", "key",
            "secret", "password", "passwd", "signedurl", "virtualkey", "litellmkey", "bearer",
            "provider", "providerid", "backend", "backendid", "workerid", "workernode",
            "storageuri", "storageref", "downloadurl", "url", "bucket", "localpath", "path",
            "credential", "credentials", "clientsecret", "privatekey", "connectionstring");

    static Map<String, Object> sanitizePayload(Map<String, Object> payload) {
        Map<String, Object> sanitized = new LinkedHashMap<>();
        payload.forEach((key, value) -> {
            String normalized = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
            sanitized.put(key, SENSITIVE_KEYS.contains(normalized) ? "[REDACTED]" : sanitize(value));
        });
        return sanitized;
    }

    @SuppressWarnings("unchecked")
    private static Object sanitize(Object value) {
        if (value instanceof Map<?, ?> nested) return sanitizePayload((Map<String, Object>) nested);
        if (value instanceof List<?> list) return list.stream().map(AuditQueryService::sanitize).toList();
        return value;
    }

    private static AuditCategory parseCategory(String category) {
        if (category == null || category.isBlank()) {
            return AuditCategory.UNKNOWN;
        }
        try {
            return AuditCategory.valueOf(category.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return AuditCategory.UNKNOWN;
        }
    }
}
