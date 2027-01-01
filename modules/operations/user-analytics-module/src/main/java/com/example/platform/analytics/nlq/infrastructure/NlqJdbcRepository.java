package com.example.platform.analytics.nlq.infrastructure;

import com.example.platform.analytics.nlq.domain.QueryHistoryRecord;
import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.analytics.nlq.domain.ReportExecution;
import com.example.platform.analytics.nlq.domain.ReportSchedule;
import com.example.platform.analytics.nlq.domain.ReportWidget;
import com.fasterxml.jackson.core.type.TypeReference;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Repository

public class NlqJdbcRepository {

    private static final TypeReference<List<ReportWidget>> WIDGET_LIST =
            new TypeReference<>() {};
    private static final TypeReference<List<String>> STRING_LIST =
            new TypeReference<>() {};

    private final JdbcTemplate jdbc;

    public NlqJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public ReportDefinition insertReport(ReportDefinition report) {
        return jdbc.queryForObject("""
                INSERT INTO analytics.nlq_report_definition
                (report_id, tenant_id, workspace_id, name, description, widgets_json, query_definitions_json,
                 created_by, visibility, schedule_json, created_at, updated_at, archived)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING *
                """, this::mapReport, report.reportId(), report.tenantId(), report.workspaceId(), report.name(),
                report.description(), NlqPersistenceJson.toJson(report.widgets()),
                NlqPersistenceJson.toJson(report.queryDefinitions()), report.createdBy(), report.visibility(),
                report.schedule() == null ? null : NlqPersistenceJson.toJson(report.schedule()),
                Timestamp.from(report.createdAt()), Timestamp.from(report.updatedAt()), report.archived());
    }

    public java.util.Optional<ReportDefinition> findReport(String tenant, String id) {
        return jdbc.query("""
                SELECT * FROM analytics.nlq_report_definition WHERE tenant_id = ? AND report_id = ?
                """, this::mapReport, tenant, id).stream().findFirst();
    }

    public List<ReportDefinition> activeReports(String tenant) {
        return jdbc.query("""
                SELECT * FROM analytics.nlq_report_definition
                WHERE tenant_id = ? AND NOT archived ORDER BY updated_at DESC, report_id
                """, this::mapReport, tenant);
    }

    /** Only the exact version checked for author and workspace access may be changed. */
    public java.util.Optional<ReportDefinition> revise(ReportDefinition current, String name,
            String description, List<ReportWidget> widgets, List<String> queries, String visibility,
            ReportSchedule schedule, boolean archive) {
        return jdbc.query("""
                UPDATE analytics.nlq_report_definition SET
                  name = COALESCE(?, name), description = COALESCE(?, description),
                  widgets_json = COALESCE(?, widgets_json), query_definitions_json = COALESCE(?, query_definitions_json),
                  visibility = COALESCE(?, visibility), schedule_json = COALESCE(?, schedule_json),
                  archived = ?, updated_at = greatest(clock_timestamp()::timestamp, updated_at + interval '1 microsecond')
                WHERE report_id = ? AND tenant_id = ? AND created_by = ?
                  AND workspace_id IS NOT DISTINCT FROM ? AND updated_at = ? AND NOT archived
                RETURNING *
                """, this::mapReport, name, description,
                widgets == null ? null : NlqPersistenceJson.toJson(widgets),
                queries == null ? null : NlqPersistenceJson.toJson(queries), visibility,
                schedule == null ? null : NlqPersistenceJson.toJson(schedule), archive,
                current.reportId(), current.tenantId(), current.createdBy(), current.workspaceId(),
                Timestamp.from(current.updatedAt())).stream().findFirst();
    }

    public void saveQueryHistory(QueryHistoryRecord record) {
        jdbc.update("""
                INSERT INTO analytics.nlq_query_history
                (query_id, user_id, tenant_id, workspace_id, question_redacted, sql_hash,
                 datasets_json, row_count, duration_ms, risk_level, status, error_code, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                record.queryId(),
                record.userId(),
                record.tenantId(),
                record.workspaceId(),
                record.questionRedacted(),
                record.sqlHash(),
                NlqPersistenceJson.toJson(record.datasets()),
                record.rowCount(),
                record.durationMs(),
                record.riskLevel(),
                record.status(),
                record.errorCode(),
                Timestamp.from(record.createdAt()));
    }

    public void saveReportExecution(ReportExecution execution) {
        jdbc.update("""
                INSERT INTO analytics.nlq_report_execution
                (execution_id, report_id, status, row_count, duration_ms, error_code, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                execution.executionId(),
                execution.reportId(),
                execution.status(),
                execution.rowCount(),
                execution.durationMs(),
                execution.errorCode(),
                Timestamp.from(execution.createdAt()));
    }

    public List<QueryHistoryRecord> loadAllQueryHistory() {
        return jdbc.query("SELECT * FROM analytics.nlq_query_history ORDER BY created_at DESC", this::mapHistory);
    }

    public List<ReportExecution> loadAllReportExecutions() {
        return jdbc.query("SELECT * FROM analytics.nlq_report_execution ORDER BY created_at DESC", this::mapExecution);
    }

    private ReportDefinition mapReport(ResultSet rs, int rowNum) throws SQLException {
        String scheduleJson = rs.getString("schedule_json");
        ReportSchedule schedule = scheduleJson != null && !scheduleJson.isBlank()
                ? NlqPersistenceJson.fromJson(scheduleJson, ReportSchedule.class)
                : null;
        return new ReportDefinition(
                rs.getString("report_id"),
                rs.getString("tenant_id"),
                rs.getString("workspace_id"),
                rs.getString("name"),
                rs.getString("description"),
                parseWidgets(rs.getString("widgets_json")),
                parseStringList(rs.getString("query_definitions_json")),
                rs.getString("created_by"),
                rs.getString("visibility"),
                schedule,
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")),
                rs.getBoolean("archived"));
    }

    private QueryHistoryRecord mapHistory(ResultSet rs, int rowNum) throws SQLException {
        return new QueryHistoryRecord(
                rs.getString("query_id"),
                rs.getString("user_id"),
                rs.getString("tenant_id"),
                rs.getString("workspace_id"),
                rs.getString("question_redacted"),
                rs.getString("sql_hash"),
                parseStringList(rs.getString("datasets_json")),
                rs.getInt("row_count"),
                rs.getLong("duration_ms"),
                rs.getString("risk_level"),
                rs.getString("status"),
                rs.getString("error_code"),
                toInstant(rs.getTimestamp("created_at")));
    }

    private ReportExecution mapExecution(ResultSet rs, int rowNum) throws SQLException {
        return new ReportExecution(
                rs.getString("execution_id"),
                rs.getString("report_id"),
                rs.getString("status"),
                rs.getInt("row_count"),
                rs.getLong("duration_ms"),
                rs.getString("error_code"),
                toInstant(rs.getTimestamp("created_at")));
    }

    private static List<ReportWidget> parseWidgets(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return NlqPersistenceJson.fromJson(json, WIDGET_LIST);
    }

    private static List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return NlqPersistenceJson.fromJson(json, STRING_LIST);
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : Instant.now();
    }
}
