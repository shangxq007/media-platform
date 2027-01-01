package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.analytics.nlq.domain.ReportSchedule;
import com.example.platform.analytics.nlq.domain.ReportWidget;
import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class ReportDefinitionService {

    private static final Logger log = LoggerFactory.getLogger(ReportDefinitionService.class);

    private final QueryAuditService queryAuditService;
    private final NlqJdbcRepository jdbcRepository;

    public ReportDefinitionService(QueryAuditService queryAuditService, NlqJdbcRepository jdbcRepository) {
        this.queryAuditService = queryAuditService;
        this.jdbcRepository = jdbcRepository;
    }

    public ReportDefinition create(String tenantId, String workspaceId, String name, String description,
            List<ReportWidget> widgets, List<String> queryDefinitions, String createdBy,
            String visibility, ReportSchedule schedule) {
        String reportId = ("rpt_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        Instant now = Instant.now();

        ReportDefinition report = new ReportDefinition(
            reportId, tenantId, workspaceId, name, description,
            widgets != null ? widgets : List.of(),
            queryDefinitions != null ? queryDefinitions : List.of(),
            createdBy, visibility == null ? "PRIVATE" : visibility, schedule, now, now, false
        );

        report = jdbcRepository.insertReport(report);
        queryAuditService.auditReportCreated(createdBy, tenantId, reportId, name);
        log.info("Created reportId={}", reportId);
        return report;
    }

    public Optional<ReportDefinition> getById(String tenantId, String reportId) {
        return jdbcRepository.findReport(tenantId, reportId);
    }

    public List<ReportDefinition> listByTenant(String tenantId) {
        return jdbcRepository.activeReports(tenantId);
    }

    public Optional<ReportDefinition> update(ReportDefinition current, String name, String description,
            List<ReportWidget> widgets, List<String> queries, String visibility, ReportSchedule schedule) {
        return jdbcRepository.revise(current, name, description, widgets, queries, visibility, schedule, false);
    }

    public boolean archive(ReportDefinition current) {
        if (current.archived()) return true;
        if (jdbcRepository.revise(current, null, null, null, null, null, null, true).isEmpty()) return false;
        queryAuditService.auditReportArchived(current.createdBy(), current.tenantId(), current.reportId());
        return true;
    }
}
