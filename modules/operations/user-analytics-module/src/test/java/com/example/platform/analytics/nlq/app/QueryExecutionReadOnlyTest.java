package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.QueryResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.sql.*;
import javax.sql.DataSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class QueryExecutionReadOnlyTest {

    private PreparedStatement statement;
    private ResultSummarizer resultSummarizer;
    private QueryExecutionService service;

    @BeforeEach
    void setUp() throws Exception {
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.createStatement()).thenReturn(mock(Statement.class));
        statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        resultSummarizer = mock(ResultSummarizer.class);
        when(resultSummarizer.summarize(any(), any())).thenReturn("Test summary");
        service = new QueryExecutionService(dataSource, new ResultRedactionService(),
                resultSummarizer, new ChartSuggestionService());
    }

    private void rows(List<Map<String, Object>> rows) throws SQLException {
        var rs = mock(ResultSet.class);
        var meta = mock(ResultSetMetaData.class);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        var columns = rows.isEmpty() ? List.<String>of() : List.copyOf(rows.getFirst().keySet());
        when(meta.getColumnCount()).thenReturn(columns.size());
        for (int i = 0; i < columns.size(); i++) when(meta.getColumnLabel(i + 1)).thenReturn(columns.get(i));
        var index = new java.util.concurrent.atomic.AtomicInteger(-1);
        when(rs.next()).thenAnswer(call -> index.incrementAndGet() < rows.size());
        when(rs.getObject(anyInt())).thenAnswer(call ->
                rows.get(index.get()).get(columns.get(call.<Integer>getArgument(0) - 1)));
    }

    @Test
    void executeReturnsRowCountFromJdbcTemplateResult() throws Exception {
        List<Map<String, Object>> mockRows = List.of(
            Map.of("job_id", "job-1", "status", "completed"),
            Map.of("job_id", "job-2", "status", "failed")
        );
        rows(mockRows);

        QueryResult result = service.execute(
            "SELECT job_id, status FROM render_jobs_report_view LIMIT 100",
            Map.of(), 100, 10);

        assertNotNull(result);
        assertTrue(result.successful());
        assertEquals(2, result.rowCount());
        assertEquals(2, result.rows().size());
        assertFalse(result.truncated());
        assertTrue(result.durationMs() >= 0);
        assertNotNull(result.queryId());
    }

    @Test
    void executeHandlesEmptyResults() throws Exception {
        rows(List.of());

        QueryResult result = service.execute(
            "SELECT job_id FROM render_jobs_report_view LIMIT 100",
            Map.of(), 100, 10);

        assertNotNull(result);
        assertEquals(0, result.rowCount());
    }

    @Test
    void executeHandlesExceptionFromJdbcTemplate() throws Exception {
        when(statement.executeQuery())
            .thenThrow(new RuntimeException("DB error"));

        QueryResult result = service.execute(
            "SELECT job_id FROM render_jobs_report_view LIMIT 100",
            Map.of(), 100, 10);

        assertNotNull(result);
        assertEquals(0, result.rowCount());
        assertNotNull(result.warnings());
        assertFalse(result.warnings().isEmpty());
        assertTrue(result.warnings().get(0).contains("failed"));
        assertFalse(result.successful());
        assertFalse(result.warnings().getFirst().contains("DB error"));
        verifyNoInteractions(resultSummarizer);
    }

    @Test
    void executeMarksTruncatedWhenResultsReachMaxRows() throws Exception {
        List<Map<String, Object>> mockRows = new java.util.ArrayList<>();
        for (int i = 0; i < 50; i++) {
            mockRows.add(Map.of("id", i));
        }
        rows(mockRows);

        QueryResult result = service.execute("SELECT id FROM test LIMIT 50", Map.of(), 50, 10);

        assertTrue(result.truncated());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("limited")));
    }

    @Test
    void executeDoesNotTruncateWhenResultsBelowMaxRows() throws Exception {
        List<Map<String, Object>> mockRows = List.of(Map.of("id", 1));
        rows(mockRows);

        QueryResult result = service.execute("SELECT id FROM test LIMIT 50", Map.of(), 50, 10);

        assertFalse(result.truncated());
    }

    @Test
    void executeBindsNamedParametersToThePreparedStatement() throws Exception {
        rows(List.of());
        QueryResult result = service.execute("SELECT count(*) FROM test WHERE tenant_id = :tenant_id LIMIT :limit",
                Map.of("tenant_id", "tenant-1", "limit", 10), 100, 10);
        assertNotNull(result);
        assertTrue(result.successful());
        assertEquals(0, result.rowCount());
        verify(statement).setString(1, "tenant-1");
        verify(statement).setObject(2, 10);
    }

    @Test
    void executePassesMaxRowsToJdbcTemplate() throws Exception {
        rows(List.of());

        service.execute("SELECT 1 AS col FROM test LIMIT 1", Map.of(), 500, 10);

        verify(statement).setMaxRows(500);
    }

    @Test
    void executePassesTimeoutToJdbcTemplate() throws Exception {
        rows(List.of());

        service.execute("SELECT 1 AS col FROM test LIMIT 1", Map.of(), 100, 15);

        verify(statement).setQueryTimeout(15);
    }

    @Test
    void executeReturnsSummaryFromSummarizer() throws Exception {
        List<Map<String, Object>> mockRows = List.of(Map.of("col1", "val1"));
        rows(mockRows);

        QueryResult result = service.execute(
            "SELECT col1 FROM test LIMIT 100", Map.of(), 100, 10);

        assertNotNull(result.summary());
        assertEquals("Test summary", result.summary());
        verify(resultSummarizer).summarize(any(), eq(mockRows));
    }

    @Test
    void executeReturnsRowsFromJdbcTemplate() throws Exception {
        List<Map<String, Object>> mockRows = List.of(
            Map.of("col1", "val1"),
            Map.of("col1", "val2")
        );
        rows(mockRows);

        QueryResult result = service.execute(
            "SELECT col1 FROM test LIMIT 100", Map.of(), 100, 10);

        assertEquals(2, result.rowCount());
        assertEquals("val1", result.rows().get(0).get("col1"));
        assertEquals("val2", result.rows().get(1).get("col1"));
    }

    @Test
    void malformedEmailIsFullyMasked() throws Exception {
        rows(List.of(Map.of("email", "invalid")));
        var result = service.execute("SELECT email FROM test LIMIT 1", Map.of(), 1, 5);
        assertTrue(result.successful());
        assertEquals("***", result.rows().getFirst().get("email"));
    }
}
