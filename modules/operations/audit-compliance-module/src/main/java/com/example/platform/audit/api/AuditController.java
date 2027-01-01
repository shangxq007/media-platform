package com.example.platform.audit.api;

import com.example.platform.audit.api.dto.CreateAuditRecordRequest;
import com.example.platform.audit.app.AuditCategory;
import com.example.platform.audit.app.AuditService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/audit/compliance")
public class AuditController {
    private final AuditService service;

    private final AuditAccess access;

    public AuditController(AuditService service, AuditAccess access) {
        this.service = service;
        this.access = access;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail invalidRecord() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid compliance record");
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        access.requireAdministrator();
        return service.overview();
    }

    @PostMapping("/records")
    public Map<String, String> create(@RequestBody CreateAuditRecordRequest request) {
        CanonicalActor actor = access.requireActor();
        // Only server-side policy decisions can produce administrative audit events and alerts.
        if (request.category() == AuditCategory.ADMIN_AUDIT
                || !actor.actorId().equals(request.actorId())
                || !actor.actorType().name().equals(request.actorType())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Invalid audit attribution");
        }
        String id = service.record(
                actor.actorType().name(),
                actor.actorId(),
                request.action(),
                request.resourceType(),
                request.resourceId(),
                request.payload(),
                request.category()
        );
        return Map.of("id", id);
    }

    @GetMapping("/records")
    public List<Map<String, Object>> recent(@RequestParam(defaultValue = "50") int limit) {
        access.requireAdministrator();
        return service.recent(Math.max(1, Math.min(limit, 200)));
    }

    @GetMapping("/records/category/{category}")
    public List<Map<String, Object>> byCategory(
            @PathVariable AuditCategory category,
            @RequestParam(defaultValue = "50") int limit) {
        access.requireAdministrator();
        return service.findByCategory(category, Math.max(1, Math.min(limit, 200)));
    }

    @GetMapping("/records/resource")
    public List<Map<String, Object>> byResource(
            @RequestParam String resourceType,
            @RequestParam String resourceId) {
        access.requireAdministrator();
        return service.findByResource(resourceType, resourceId);
    }
}
