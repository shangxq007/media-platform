package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.analytics.nlq.domain.ReportExecution;
import com.example.platform.analytics.nlq.domain.SqlSafetyResult;
import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class ReportExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ReportExecutionService.class);

    private final QueryExecutionService queryExecutionService;
    private final SqlSafetyValidator sqlSafetyValidator;
    private final SqlScopeInjector sqlScopeInjector;
    private final QueryAuditService queryAuditService;
    private final NlqJdbcRepository jdbcRepository;

    public ReportExecutionService(QueryExecutionService queryExecutionService,
            SqlSafetyValidator sqlSafetyValidator, SqlScopeInjector sqlScopeInjector,
            QueryAuditService queryAuditService, NlqJdbcRepository jdbcRepository) {
        this.queryExecutionService = queryExecutionService;
        this.sqlSafetyValidator = sqlSafetyValidator;
        this.sqlScopeInjector = sqlScopeInjector;
        this.queryAuditService = queryAuditService;
        this.jdbcRepository = jdbcRepository;
    }

    public ReportExecution execute(ReportDefinition report, String userId) {
        String tenantId = report.tenantId();
        String workspaceId = report.workspaceId();
        String executionId = "rpx_" + java.util.UUID.randomUUID().toString().replace("-", "");
        long start = System.nanoTime();

        if (report.archived()) {
            return finish(executionId, report, userId, start, "ARCHIVED", 0, "NLQ_REPORT_NOT_FOUND");
        }
        List<String> queryDefs = report.queryDefinitions();
        if (queryDefs == null) queryDefs = List.of();
        int totalRows = 0;
        String lastStatus = "SUCCESS";

        for (String sql : queryDefs) {
            SqlSafetyResult safety = sqlSafetyValidator.validate(sql, Set.of());
            if (!safety.safe()) {
                return finish(executionId, report, userId, start, "UNSAFE", 0, "NLQ_SQL_UNSAFE");
            }

            String scopedSql = sqlScopeInjector.injectScope(sql, tenantId, workspaceId,
                userId, false, false);
            Map<String, Object> scopeParams = sqlScopeInjector.buildScopeParameters(
                tenantId, workspaceId, userId, false, false);

            var result = queryExecutionService.execute(scopedSql, scopeParams, 1000, 10);
            totalRows += result.rowCount();

            if (result.warnings() != null && result.warnings().stream().anyMatch(w -> w.contains("failed"))) {
                lastStatus = "FAILED";
                break;
            }
        }

        return finish(executionId, report, userId, start, lastStatus, totalRows, null);
    }

    private ReportExecution finish(String executionId, ReportDefinition report, String userId, long start,
            String status, int rows, String error) {
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        var execution = new ReportExecution(executionId, report.reportId(), status, rows,
                durationMs, error, Instant.now());
        jdbcRepository.saveReportExecution(execution);
        queryAuditService.auditReportExecuted(userId, report.tenantId(), report.reportId(), durationMs);
        log.info("Report execution {} status={} rows={}", executionId, status, rows);
        return execution;
    }
}
