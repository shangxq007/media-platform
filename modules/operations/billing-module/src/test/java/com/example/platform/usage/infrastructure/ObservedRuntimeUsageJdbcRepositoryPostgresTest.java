package com.example.platform.usage.infrastructure;

import static com.example.platform.billing.ConcurrentCalls.concurrently;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.usage.api.ObservedRuntimeUsage;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;
import com.example.platform.usage.api.RuntimeOutcome;
import com.example.platform.usage.api.UsageDimension;
import com.example.platform.usage.api.UsageProvenance;
import com.example.platform.usage.api.UsageQuantity;
import com.example.platform.usage.api.UsageUnit;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ObservedRuntimeUsageJdbcRepositoryPostgresTest extends PostgresTestContainerSupport {

    private static final Instant OCCURRED = Instant.parse("2026-08-29T08:00:00Z");
    private static final Instant OBSERVED = Instant.parse("2026-08-29T08:00:01Z");
    private static final Instant RECORDED = Instant.parse("2026-08-29T08:00:02Z");

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private ObservedRuntimeUsageJdbcRepository repository;

    @BeforeAll
    static void createSchema() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void closeDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE TABLE billing.rated_usage_record, billing.billable_usage, billing.observed_runtime_usage");
        repository = new ObservedRuntimeUsageJdbcRepository(jdbc);
    }

    @Test
    void exactReplayReturnsPriorObservationAndOneRow() {
        ObservedRuntimeUsage first = repository.append(observation(
                "tenant-a", "attempt-1", "idem-1", 1_501, RuntimeOutcome.SUCCEEDED));
        ObservedRuntimeUsage replay = repository.append(observation(
                "tenant-a", "attempt-1", "idem-1", 1_501, RuntimeOutcome.SUCCEEDED));

        assertEquals(first, replay);
        assertEquals(1L, countRows());
    }

    @Test
    void sameKeyWithDifferentSemanticPayloadFailsClosed() {
        repository.append(observation(
                "tenant-a", "attempt-1", "idem-1", 1_501, RuntimeOutcome.SUCCEEDED));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> repository.append(observation(
                        "tenant-a", "attempt-1", "idem-1", 1_502, RuntimeOutcome.SUCCEEDED)));

        assertEquals("Idempotency key reused with different observed usage payload",
                failure.getMessage());
        assertEquals(1L, countRows());
    }

    @Test
    void everyObservationFieldRoundTrips() {
        ObservedRuntimeUsage expected = observation(
                "tenant-a", "attempt-1", "round-trip", 1_501, RuntimeOutcome.FAILED);
        ObservedRuntimeUsage saved = repository.append(expected);
        ObservedRuntimeUsage loaded = repository.findByTenantAndId(
                "tenant-a", saved.observedUsageId()).orElseThrow();

        assertEquals(saved, loaded);
        assertEquals("project-a", loaded.projectId());
        assertEquals("execution-a", loaded.executionRef());
        assertEquals(OCCURRED, loaded.occurredAt());
        assertEquals(RuntimeOutcome.FAILED, loaded.outcome());
        assertEquals("source-ref-a", loaded.sourceReference());
        assertEquals("trace-a", loaded.traceId());
    }

    @Test
    void subMicrosecondRoundingMatchesStoredObservationAndStillRejectsChangedTime() {
        var input = preciseObservation(499);
        var first = repository.append(input);
        assertEquals(OCCURRED, first.occurredAt());
        assertEquals(OBSERVED.plusNanos(1_000), first.observedAt());
        assertEquals(RECORDED.plusSeconds(1), first.recordedAt());
        assertEquals(first, repository.findByTenantAndId("tenant-a", first.observedUsageId()).orElseThrow());
        assertEquals(first, repository.append(input));
        assertEquals(first, repository.append(preciseObservation(499)));
        assertThrows(IllegalStateException.class, () -> repository.append(preciseObservation(500)));
        assertEquals(1L, countRows());
    }

    private static ObservedRuntimeUsage preciseObservation(int nanos) {
        return ObservedRuntimeUsage.observe("tenant-a", "project-a", new CanonicalActorRef("user-a", "USER"),
                OperationRef.of("operation-a", "attempt-a"), "execution-a", new ProviderRef("provider-a"),
                "capability-a", UsageDimension.DURATION, UsageQuantity.fromBaseUnits(1, UsageUnit.MILLISECONDS),
                RuntimeOutcome.SUCCEEDED, OCCURRED.plusNanos(nanos), OBSERVED.plusNanos(500),
                RECORDED.plusNanos(999_999_999), UsageProvenance.REPORTED, "runtime", "source-ref-a",
                "trace-a", "precision");
    }

    @Test
    void readsAreTenantScoped() {
        ObservedRuntimeUsage saved = repository.append(observation(
                "tenant-a", "attempt-1", "tenant-key", 1, RuntimeOutcome.SUCCEEDED));

        assertTrue(repository.findByTenantAndId("tenant-b", saved.observedUsageId()).isEmpty());
        assertTrue(repository.findByTenantAndIdempotencyKey("tenant-b", "tenant-key").isEmpty());
        assertEquals(1, repository.findByTenant("tenant-a").size());
        assertEquals(0, repository.findByTenant("tenant-b").size());
    }

    @Test
    void concurrentDuplicateCreatesOneRow() throws Exception {
        List<ObservedRuntimeUsage> results = concurrently(12, 30, ignored -> repository.append(observation(
                "tenant-a", "attempt-1", "concurrent-key", 9, RuntimeOutcome.SUCCEEDED)));

        assertEquals(1, results.stream().distinct().count());
        assertEquals(1L, countRows());
    }

    @Test
    void sameOperationWithNewAttemptIsDistinct() {
        ObservedRuntimeUsage first = repository.append(observation(
                "tenant-a", "attempt-1", "attempt-key-1", 1, RuntimeOutcome.SUCCEEDED));
        ObservedRuntimeUsage second = repository.append(observation(
                "tenant-a", "attempt-2", "attempt-key-2", 1, RuntimeOutcome.SUCCEEDED));

        assertNotEquals(first.observedUsageId(), second.observedUsageId());
        assertEquals(2L, countRows());
    }

    @Test
    void failedButConsumedOperationIsAccepted() {
        ObservedRuntimeUsage saved = repository.append(observation(
                "tenant-a", "attempt-failed", "failed-key", 800, RuntimeOutcome.FAILED));

        assertEquals(RuntimeOutcome.FAILED, saved.outcome());
        assertEquals(800, saved.quantity().baseUnits());
        assertEquals(1L, countRows());
    }

    private static ObservedRuntimeUsage observation(
            String tenantId, String attemptId, String idempotencyKey, long quantity,
            RuntimeOutcome outcome) {
        return ObservedRuntimeUsage.observe(
                tenantId,
                "project-a",
                new CanonicalActorRef("user-a", "USER"),
                OperationRef.of("operation-a", attemptId),
                "execution-a",
                new ProviderRef("provider-a"),
                "capability-a",
                UsageDimension.DURATION,
                UsageQuantity.fromBaseUnits(quantity, UsageUnit.MILLISECONDS),
                outcome,
                OCCURRED,
                OBSERVED,
                RECORDED,
                UsageProvenance.REPORTED,
                "runtime",
                "source-ref-a",
                "trace-a",
                idempotencyKey);
    }

    private static long countRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM billing.observed_runtime_usage", Long.class);
    }
}
