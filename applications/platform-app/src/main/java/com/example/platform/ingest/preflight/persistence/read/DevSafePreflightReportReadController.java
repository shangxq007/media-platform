package com.example.platform.ingest.preflight.persistence.read;

import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.ingest.preflight.persistence.retention.SafePreflightReportRetentionDryRunResponse;
import com.example.platform.ingest.preflight.persistence.retention.SafePreflightReportRetentionDryRunService;
import com.example.platform.ingest.preflight.persistence.retention.SafePreflightReportRetentionDryRunStrategy;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@org.springframework.context.annotation.Profile("dev")
@RequestMapping("/dev/tenants/{tenantId}/projects/{projectId}/ingest/preflight/safe-reports")
public class DevSafePreflightReportReadController {

    private final SafePreflightReportReadService service;

    private final SafePreflightReportRetentionDryRunService retention;
    private final ProjectReadQuery projects;

    public DevSafePreflightReportReadController(SafePreflightReportReadService service,
            SafePreflightReportRetentionDryRunService retention, ProjectReadQuery projects) {
        this.service = service;
        this.retention = retention;
        this.projects = projects;
    }

    @GetMapping
    public ResponseEntity<SafePreflightReportRecordListResponse> listRecords(
            @PathVariable String tenantId,
            @PathVariable String projectId,
            @RequestParam(required = false) String rawMediaProductId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {

        projects.getProject(tenantId, projectId);
        if (offset < 0) return ResponseEntity.badRequest().build();
        if (limit < 1 || limit > 100) {
            limit = 50;
        }

        var response = service.listRecords(tenantId, projectId, rawMediaProductId, limit, offset);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{recordId}")
    public ResponseEntity<SafePreflightReportRecordDetailResponse> getRecord(
            @PathVariable String tenantId,
            @PathVariable String projectId,
            @PathVariable Long recordId) {

        projects.getProject(tenantId, projectId);
        Optional<SafePreflightReportRecordDetailResponse> record = service.getRecord(tenantId, projectId, recordId);
        return record.map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/retention/dry-run")
    public ResponseEntity<SafePreflightReportRetentionDryRunResponse> dryRun(
            @PathVariable String tenantId,
            @PathVariable String projectId,
            @RequestParam(defaultValue = "100") int batchLimit,
            @RequestParam(defaultValue = "PHYSICAL_DELETE_CANDIDATE") SafePreflightReportRetentionDryRunStrategy strategy) {

        projects.getProject(tenantId, projectId);
        var response = retention.executeDryRun(tenantId, projectId, batchLimit, strategy);
        return ResponseEntity.ok(response);
    }
}
