package com.example.platform.analytics.nlq.infrastructure;

import com.example.platform.analytics.nlq.domain.QueryHistoryRecord;
import com.example.platform.analytics.nlq.api.ReportController;
import com.example.platform.analytics.nlq.app.*;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.Optional;
import java.util.Set;
import static org.mockito.Mockito.*;
import com.example.platform.analytics.nlq.domain.ReportDefinition;
import com.example.platform.analytics.nlq.domain.ReportExecution;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NlqJdbcRepositoryTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private NlqJdbcRepository repository;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        // Use the migrated schema in the isolated PG18 target. No local replacement DDL.
    }

    @BeforeEach
    void setUp() {
        var jdbc = new JdbcTemplate(dataSource);
        repository = new NlqJdbcRepository(jdbc);
    }

    @Test
    void shouldPersistReportQueryHistoryAndExecution() {
        Instant now = Instant.now();
        ReportDefinition report = new ReportDefinition(
                "rpt-1", "t1", "ws1", "Usage Report", "desc",
                List.of(), List.of("SELECT 1"), "user-1", "PRIVATE", null, now, now, false);
        repository.insertReport(report);

        QueryHistoryRecord history = new QueryHistoryRecord(
                "qry-1", "user-1", "t1", "ws1", "how many?", "hash1",
                List.of("usage"), 1, 10L, "LOW", "SUCCESS", null, now);
        int historyBefore = repository.loadAllQueryHistory().size();
        repository.saveQueryHistory(history);

        ReportExecution execution = new ReportExecution(
                "rpx-1", "rpt-1", "SUCCESS", 1, 10L, null, now);
        int previousExecutions = repository.loadAllReportExecutions().size();
        repository.saveReportExecution(execution);
        assertEquals(previousExecutions + 1, repository.loadAllReportExecutions().size());

        assertEquals(1, repository.activeReports("t1").size());
        assertEquals(historyBefore + 1, repository.loadAllQueryHistory().size());
        assertEquals(1, repository.loadAllReportExecutions().stream()
                .filter(item -> item.executionId().equals("rpx-1")).count());
        assertEquals(List.of("SELECT 1"), repository.findReport("t1", "rpt-1").orElseThrow().queryDefinitions());
        assertTrue(repository.findReport("other", "rpt-1").isEmpty());
        assertEquals(1, repository.loadAllQueryHistory().stream().filter(q -> q.queryId().equals("qry-1")).count());
    }

    @Test
    void reportAccessUsesCommittedDefinitionsAndRejectsStaleChanges() {
        var audit = mock(QueryAuditService.class);
        var reports = new ReportDefinitionService(audit, repository);
        var other = new ReportDefinitionService(audit, new NlqJdbcRepository(new JdbcTemplate(dataSource)));
        var stored = reports.create("tenant", null, "Initial", null, List.of(), List.of(), "author", null, null);
        assertEquals("PRIVATE", stored.visibility());
        assertTrue(other.getById("peer", stored.reportId()).isEmpty());
        var current = other.getById("tenant", stored.reportId()).orElseThrow();
        var revised = reports.update(stored, "Revised", null, null, null, null, null).orElseThrow();
        assertTrue(other.update(current, "Stale", null, null, null, "TENANT", null).isEmpty());
        assertFalse(other.archive(current));
        assertEquals(revised, other.getById("tenant", stored.reportId()).orElseThrow());
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                reports.update(revised, "x".repeat(256), null, null, null, null, null));
        assertEquals(revised, reports.getById("tenant", stored.reportId()).orElseThrow());

        var queries = mock(QueryExecutionService.class);
        var runs = new ReportExecutionService(queries, new SqlSafetyValidator(), new SqlScopeInjector(), audit, repository);
        var actor = new java.util.concurrent.atomic.AtomicReference<>("peer");
        var api = new ReportController(other, runs, null,
                () -> Optional.of(CanonicalActor.user(actor.get(), TenantContext.get(), Set.of(), "test")), null);
        int before = repository.loadAllReportExecutions().size();
        try {
            TenantContext.set("tenant");
            assertThrows(PlatformException.class, () -> api.executeReport(stored.reportId(), null, null, null, false));
            actor.set("author");
            TenantContext.set("foreign");
            assertThrows(PlatformException.class, () -> api.executeReport(stored.reportId(), null, null, null, false));
            assertEquals(before, repository.loadAllReportExecutions().size());
            TenantContext.set("tenant");
            assertEquals("SUCCESS", api.executeReport(stored.reportId(), null, null, null, false).get("status"));
            verify(audit).auditReportExecuted(eq("author"), eq("tenant"), eq(stored.reportId()), anyLong());
            assertTrue(reports.archive(revised));
            assertTrue(other.listByTenant("tenant").isEmpty());
            assertEquals("ARCHIVED", api.executeReport(stored.reportId(), null, null, null, false).get("status"));
            assertEquals(before + 2, repository.loadAllReportExecutions().size());
            verifyNoInteractions(queries);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void perStatementLimitsAndReadOnlyTransactionDoNotLeakAcrossConnections() throws Exception {
        var service = new QueryExecutionService(dataSource, new ResultRedactionService(),
                mock(ResultSummarizer.class), new ChartSuggestionService());
        String sql = "SELECT current_setting('transaction_read_only') AS mode, :scope AS scope, i FROM generate_series(1, 9) i";
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> service.execute(sql, java.util.Map.of("scope", "a"), 2, 5));
            var b = pool.submit(() -> service.execute(sql, java.util.Map.of("scope", "b"), 7, 10));
            var first = a.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var second = b.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(first.successful() && second.successful());
            assertEquals(2, first.rowCount());
            assertEquals(7, second.rowCount());
            assertTrue(first.rows().stream().allMatch(row -> row.get("mode").equals("on") && row.get("scope").equals("a")));
            assertTrue(second.rows().stream().allMatch(row -> row.get("mode").equals("on") && row.get("scope").equals("b")));
        }
        var failure = service.execute("SELECT 1 / 0", java.util.Map.of(), 1, 5);
        assertFalse(failure.successful());
        assertEquals(List.of("Query execution failed"), failure.warnings());
        var history = new QueryHistoryService(repository);
        var saved = history.record(failure, "author", "tenant", null, "SELECT 1 / 0", List.of(), "LOW");
        assertEquals(failure.queryId(), saved.queryId());
        var restored = repository.loadAllQueryHistory().stream()
                .filter(item -> failure.queryId().equals(item.queryId())).findFirst().orElseThrow();
        assertEquals("FAILED", restored.status());
        assertEquals("NLQ_EXECUTION_FAILED", restored.errorCode());
        assertNull(restored.questionRedacted());
        assertEquals("off", new JdbcTemplate(dataSource).queryForObject("SHOW transaction_read_only", String.class));
    }
}
