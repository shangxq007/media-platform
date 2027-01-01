package com.example.platform.billing.infrastructure;

import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.billing.usage.CostType;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.billing.usage.ProviderCostObservation;
import com.example.platform.usage.api.ProviderRef;
import com.example.platform.shared.test.PostgresTestContainerSupport;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies cost↔usage correlation: a {@link ProviderCostObservation} linked to a usage
 * record via {@code usage_record_id} is retrievable by that usage record id, and costs are
 * queryable by operation.
 */
class ProviderCostObservationCorrelationTest extends PostgresTestContainerSupport {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    private static javax.sql.DataSource dataSource;
    private ProviderCostObservationJdbcRepository repository;

    @BeforeAll
    static void setUpDatabase() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
    }

    @org.junit.jupiter.api.AfterAll
    static void closeDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("TRUNCATE TABLE billing.provider_cost_observation");
        repository = new ProviderCostObservationJdbcRepository(jdbc);
    }

    private static ProviderCostObservation observation(String idemKey, String operationRef,
            String usageRecordId, CostType costType) {
        return ProviderCostObservation.record(
                "tenant-1",
                "project-1",
                new CanonicalActorRef("user-1", "USER"),
                OperationRef.of(operationRef, "attempt-1"),
                null,
                new ProviderRef("provider-1"),
                "capability-1",
                new BigDecimal("1999"),
                "USD",
                costType,
                "provider-report",
                NOW,
                usageRecordId,
                idemKey);
    }

    @Test
    void findByUsageRecordId_returnsLinkedCostObservations() {
        repository.insert(observation("idem-corr-1", "op-1", "usg-100", CostType.REPORTED));
        repository.insert(observation("idem-corr-2", "op-2", "usg-200", CostType.ESTIMATED));
        // Unrelated observation linked to a different usage record.
        repository.insert(observation("idem-corr-3", "op-3", "usg-300", CostType.DERIVED));

        List<ProviderCostObservation> found = repository.findByUsageRecordId("tenant-1", "usg-100");

        assertEquals(1, found.size());
        assertEquals("usg-100", found.get(0).usageRecordId());
        assertEquals("op-1", found.get(0).operationRef().operationId());
        assertEquals(CostType.REPORTED, found.get(0).costType());
    }

    @Test
    void sharedCorrelationIdsReturnOnlyTheRequestedTenantAndNeverInventAnAttempt() {
        for (var tenant : List.of("tenant-1", "tenant-2")) {
            repository.insert(ProviderCostObservation.record(tenant, "project", null,
                    OperationRef.of("shared"), "execution", new ProviderRef("provider"), "render",
                    BigDecimal.ONE, "USD", CostType.REPORTED, "runtime", NOW, "shared-usage", tenant));
        }
        for (var tenant : List.of("tenant-1", "tenant-2")) {
            var matches = repository.findByUsageRecordId(tenant, "shared-usage");
            assertEquals(1, matches.size());
            assertEquals(matches, repository.findByOperationRef(tenant, "shared"));
            var cost = matches.getFirst();
            assertEquals(tenant, cost.tenantId());
            assertEquals("execution", cost.executionRef());
            assertNull(cost.operationRef().attemptId());
        }
    }

    @Test
    void findByUsageRecordId_noneReturnsEmpty() {
        assertTrue(repository.findByUsageRecordId("tenant-1", "usg-absent").isEmpty());
    }

    @Test
    void findByOperationRef_returnsCostObservationsForOperation() {
        repository.insert(observation("idem-op-1", "op-shared", "usg-100", CostType.REPORTED));
        repository.insert(observation("idem-op-2", "op-shared", "usg-101", CostType.ESTIMATED));
        repository.insert(observation("idem-op-3", "op-other", "usg-200", CostType.DERIVED));

        List<ProviderCostObservation> found = repository.findByOperationRef("tenant-1", "op-shared");

        assertEquals(2, found.size());
        assertTrue(found.stream().allMatch(o -> "op-shared".equals(o.operationRef().operationId())));
    }

    @Test
    void findByOperationRef_noneReturnsEmpty() {
        assertTrue(repository.findByOperationRef("tenant-1", "op-absent").isEmpty());
    }
}
