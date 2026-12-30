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
        repository.saveQueryHistory(history);

        ReportExecution execution = new ReportExecution(
                "rpx-1", "rpt-1", "SUCCESS", 1, 10L, null, now);
        int previousExecutions = repository.loadAllReportExecutions().size();
        repository.saveReportExecution(execution);
        assertEquals(previousExecutions + 1, repository.loadAllReportExecutions().size());

        assertEquals(1, repository.activeReports("t1").size());
        assertEquals(1, repository.loadAllQueryHistory().size());
        assertEquals(1, repository.loadAllReportExecutions().stream()
                .filter(item -> item.executionId().equals("rpx-1")).count());
        assertEquals(List.of("SELECT 1"), repository.findReport("t1", "rpt-1").orElseThrow().queryDefinitions());
        assertTrue(repository.findReport("other", "rpt-1").isEmpty());
        assertEquals("qry-1", repository.loadAllQueryHistory().getFirst().queryId());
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
}
