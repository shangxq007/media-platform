package com.example.platform.audit.app;

import static com.example.platform.typedschema.jooq.generated.policy.tables.AuditRecords.AUDIT_RECORDS;

import com.example.platform.shared.web.TenantContext;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final DSLContext dsl;
    private final Optional<AuditAlertService> alertService;

    public AuditService(DSLContext dsl, @Autowired(required = false) AuditAlertService alertService) {
        this.dsl = dsl;
        this.alertService = Optional.ofNullable(alertService);
    }

    private static org.jooq.Condition visibleScope() {
        String tenant = TenantContext.get();
        return tenant == null ? org.jooq.impl.DSL.falseCondition()
                : AUDIT_RECORDS.EVENT_TENANT.eq(tenant).and(AUDIT_RECORDS.EVENT_SCOPE.eq("TENANT"));
    }

    public Map<String, Object> overview() {
        int total = dsl.fetchCount(AUDIT_RECORDS, visibleScope());
        return Map.of(
                "module", "audit-compliance-module",
                "status", "active",
                "description", "审计与合规模块，负责关键操作审计、配置变更审计与查询。",
                "totalRecords", total
        );
    }

    public String record(String actorType, String actorId, String action,
            String resourceType, String resourceId, Object payload) {
        return record(actorType, actorId, action, resourceType, resourceId, payload, null);
    }

    public String record(String actorType, String actorId, String action,
            String resourceType, String resourceId, Object payload, AuditCategory category) {
        return recordWithId("aud_"+java.util.UUID.randomUUID().toString().replace("-",""),actorType,actorId,action,resourceType,resourceId,payload,category);
    }

    /** Idempotent database audit effect for an opaque defining-domain fact identity. */
    public String recordFact(String factKey,String actorType,String actorId,String action,
            String resourceType,String resourceId,Object payload,AuditCategory category) {
        if(factKey==null||factKey.isBlank())throw new IllegalArgumentException("fact identity required");
        String id="aud_"+java.util.UUID.nameUUIDFromBytes(factKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return recordWithId(id,actorType,actorId,action,resourceType,resourceId,payload,category);
    }

    private String recordWithId(String id,String actorType,String actorId,String action,
            String resourceType,String resourceId,Object payload,AuditCategory category) {
        String categoryName = category == null ? AuditCategory.UNKNOWN.name() : category.name();
        String tenant = TenantContext.get();
        int inserted=dsl.insertInto(AUDIT_RECORDS)
                .columns(
                        AUDIT_RECORDS.ID,
                        AUDIT_RECORDS.ACTOR_TYPE,
                        AUDIT_RECORDS.ACTOR_ID,
                        AUDIT_RECORDS.ACTION,
                        AUDIT_RECORDS.RESOURCE_TYPE,
                        AUDIT_RECORDS.RESOURCE_ID,
                        AUDIT_RECORDS.PAYLOAD,
                        AUDIT_RECORDS.CATEGORY,
                        AUDIT_RECORDS.CREATED_AT, AUDIT_RECORDS.EVENT_TENANT, AUDIT_RECORDS.EVENT_SCOPE
                )
                .values(
                        id,
                        actorType,
                        actorId,
                        action,
                        resourceType,
                        resourceId,
                        payload == null ? null : AuditPayloadJson.toJson(payload),
                        categoryName,
                        LocalDateTime.now(), tenant, tenant == null ? "SYSTEM" : "TENANT"
                )
                .onConflict(AUDIT_RECORDS.ID).doNothing().execute();
        if(inserted==0)return id;

        if (alertService.isPresent()) {
            try {
                String result = extractResultFromPayload(payload);
                alertService.get().evaluate(categoryName, action, actorType, actorId,
                        resourceType, resourceId, tenant,
                        result, "", "");
            } catch (Exception e) {
                log.warn("Alert evaluation failed for audit {}: {}", id, e.getMessage());
            }
        }

        return id;
    }

    public List<Map<String, Object>> recent(int limit) {
        return dsl.select().from(AUDIT_RECORDS).where(visibleScope())
                .orderBy(AUDIT_RECORDS.CREATED_AT.desc())
                .limit(limit)
                .fetchMaps();
    }

    public List<Map<String, Object>> findByCategory(AuditCategory category, int limit) {
        return dsl.select().from(AUDIT_RECORDS).where(visibleScope())
                .and(AUDIT_RECORDS.CATEGORY.eq(category.name()))
                .orderBy(AUDIT_RECORDS.CREATED_AT.desc())
                .limit(limit)
                .fetchMaps();
    }

    public List<Map<String, Object>> findByResource(String resourceType, String resourceId) {
        return dsl.select().from(AUDIT_RECORDS).where(visibleScope())
                .and(AUDIT_RECORDS.RESOURCE_TYPE.eq(resourceType))
                .and(AUDIT_RECORDS.RESOURCE_ID.eq(resourceId))
                .orderBy(AUDIT_RECORDS.CREATED_AT.desc())
                .fetchMaps();
    }

    @SuppressWarnings("unchecked")
    private static String extractResultFromPayload(Object payload) {
        if (payload instanceof Map<?, ?> map) {
            Object result = map.get("result");
            return result != null ? result.toString() : null;
        }
        if (payload instanceof String str && !str.isBlank()) {
            try {
                Map<?, ?> map = OBJECT_MAPPER.readValue(str, Map.class);
                Object result = map.get("result");
                return result != null ? result.toString() : null;
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

}
