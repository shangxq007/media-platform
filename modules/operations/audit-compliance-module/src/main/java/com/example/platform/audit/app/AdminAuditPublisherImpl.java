package com.example.platform.audit.app;

import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.auditcontract.api.AdminAuditPublisher;
import com.example.platform.audit.logging.AdminAuditLogger;
import com.example.platform.observability.context.ObservationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import com.example.platform.auditcontract.api.AdminAuditDetails;

/**
 * Default implementation of {@link AdminAuditPublisher}.
 *
 * <p>Publishes admin audit events by:
 * <ol>
 *   <li>Outputting structured SLF4J logs via {@link AdminAuditLogger}</li>
 *   <li>Persisting to {@code audit_records} via {@link AuditPort}</li>
 *   <li>Sanitizing sensitive fields in details</li>
 * </ol>
 *
 * <p>Persistence failures are caught and logged as warnings — they never
 * affect the caller's business logic.
 */
@Component
public class AdminAuditPublisherImpl implements AdminAuditPublisher {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditPublisherImpl.class);

    private final AuditPort auditPort;
    private final ObservationContext observationContext;

    public AdminAuditPublisherImpl(AuditPort auditPort, ObservationContext observationContext) {
        this.auditPort = auditPort;
        this.observationContext = observationContext;
    }

    @Override
    public void publish(String actor, String roles, String action,
                        String targetResourceType, String targetResourceId,
                        String targetTenantId, String result) {
        publish(actor, roles, action, targetResourceType, targetResourceId,
                targetTenantId, result, null);
    }

    @Override
    public void publish(String actor, String roles, String action,
                        String targetResourceType, String targetResourceId,
                        String targetTenantId, String result,
                        Map<String, String> details) {
        Map<String, String> safeDetails = AdminAuditDetails.sanitize(details);

        // 1. Always output SLF4J structured log
        AdminAuditLogger.log(actor, roles, action, targetResourceType, targetResourceId,
                targetTenantId, result, safeDetails != null ? safeDetails : Map.of());

        // 2. Persist to audit_records
        persist(actor, roles, action, targetResourceType, targetResourceId,
                targetTenantId, result, safeDetails);
    }

    private void persist(String actor, String roles, String action,
                         String targetResourceType, String targetResourceId,
                         String targetTenantId, String result,
                         Map<String, String> details) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("roles", roles);
            payload.put("targetTenantId", targetTenantId);
            payload.put("result", result);
            var snapshot = observationContext.snapshot();
            payload.put("requestId", safe(snapshot.requestId()));
            payload.put("traceId", safe(snapshot.traceId()));
            if (details != null && !details.isEmpty()) {
                payload.put("details", details);
            }

            auditPort.record("ADMIN", action, AuditCategory.ADMIN_AUDIT.name(),
                    targetResourceType != null ? targetResourceType : "unknown",
                    targetResourceId, payload);
        } catch (Exception e) {
            log.warn("Failed to persist admin audit for action {}", action);
        }
    }

    private static String safe(String value) {
        return value != null ? value : "";
    }
}
