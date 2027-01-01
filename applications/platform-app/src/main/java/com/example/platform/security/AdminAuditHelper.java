package com.example.platform.security;

import com.example.platform.auditcontract.api.AdminAuditPublisher;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import com.example.platform.auditcontract.api.AdminAuditDetails;

/**
 * Helper for logging admin cross-tenant operations.
 *
 * <p>Extracts actor/roles from request and delegates to {@link AdminAuditPublisher}
 * which handles both SLF4J output and audit_records persistence.
 *
 * <p>Standard Spring bean — inject via constructor, do NOT use static methods.
 */
@Component
public class AdminAuditHelper {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditHelper.class);

    private final AdminAuditPublisher publisher;

    public AdminAuditHelper(AdminAuditPublisher publisher) {
        this.publisher = publisher;
    }

    /**
     * Log an admin action, extracting actor and roles from the request.
     */
    public void log(HttpServletRequest request, String action,
                    String targetResourceType, String targetResourceId,
                    String targetTenantId, String result) {
        log(request, action, targetResourceType, targetResourceId, targetTenantId, result, null);
    }

    /**
     * Log an admin action with additional details.
     */
    public void log(HttpServletRequest request, String action,
                    String targetResourceType, String targetResourceId,
                    String targetTenantId, String result,
                    Map<String, String> details) {
        String actor = extractActor(request);
        String roles = extractRoles(request);
        Map<String, String> safeDetails = AdminAuditDetails.sanitize(details);

        try {
            publisher.publish(actor, roles, action, targetResourceType, targetResourceId,
                    targetTenantId, result, safeDetails);
        } catch (Exception e) {
            log.warn("AdminAuditPublisher failed for action {}", action);
        }
    }

    /**
     * Log a denied admin action. Convenience method that sets result=DENIED.
     */
    public void logDenied(HttpServletRequest request, String action,
                          String targetResourceType, String targetResourceId,
                          String targetTenantId) {
        log(request, action, targetResourceType, targetResourceId, targetTenantId, "DENIED");
    }

    // ==================== Stateless utility methods (safe as static) ====================

    static String extractActor(HttpServletRequest request) {
        Object subject = request.getAttribute("jwt.subject");
        if (subject != null && !subject.toString().isBlank()) {
            return subject.toString();
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null) {
            return auth.getName();
        }
        return "anonymous";
    }

    static String extractRoles(HttpServletRequest request) {
        Object rolesAttr = request.getAttribute("jwt.roles");
        if (rolesAttr instanceof List<?> roles) {
            return String.join(",", roles.stream().map(Object::toString).toList());
        } else if (rolesAttr instanceof String rolesStr) {
            return rolesStr;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getAuthorities() != null) {
            return auth.getAuthorities().stream()
                    .map(a -> a.getAuthority())
                    .reduce((a, b) -> a + "," + b)
                    .orElse("none");
        }
        return "none";
    }
}
