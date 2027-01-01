package com.example.platform.billing.usage;

import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;

import com.example.platform.billing.infrastructure.ProviderCostObservationJdbcRepository;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.outbox.app.PostgresNotificationService;
import com.example.platform.shared.test.PostgresTestContainerSupport;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        classes = CostObservationEmissionServiceTest.TestConfig.class,
        properties = {
            "spring.flyway.enabled=false",
            "spring.sql.init.mode=never"
        })
class CostObservationEmissionServiceTest extends PostgresTestContainerSupport {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");
    @Autowired
    private DSLContext dsl;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CostObservationEmissionService emissionService;

    @BeforeAll
    static void setUpDatabase() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
    }

    @BeforeEach
    void setUp() {
        dsl.execute("TRUNCATE TABLE infrastructure.outbox_events");
        jdbcTemplate.execute("TRUNCATE TABLE billing.provider_cost_observation");
    }

    private static ProviderCostObservation observation(String tenant, String idemKey,
            CostType costType, String usageRecordId) {
        return ProviderCostObservation.record(
                tenant,
                "project-1",
                new CanonicalActorRef("user-1", "USER"),
                OperationRef.of("op-1", "attempt-1"),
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
    void persistCostWithOutbox_persistsCostAndOutboxEvent() throws Exception {
        ProviderCostObservation saved = emissionService.persistCostWithOutbox(
                observation("tenant-1", "idem-cost-happy", CostType.REPORTED, "usg-123"));

        // Cost row present with provenance preserved.
        assertEquals(1L, countCost());
        assertEquals(new BigDecimal("1999"), saved.amountMinor());
        assertEquals("USD", saved.currencyCode());
        assertEquals(CostType.REPORTED, saved.costType());

        // Outbox event present with correct shape.
        assertEquals(1L, countOutbox());
        Map<String, Object> event = dsl.select().from("infrastructure.outbox_events").fetchMaps().get(0);
        assertEquals("PROVIDER_COST", event.get("aggregate_type"));
        assertEquals(saved.observationId(), event.get("aggregate_id"));
        assertEquals("COST_OBSERVED", event.get("event_type"));

        // Bounded payload carries stable, non-secret data only.
        var router = new com.example.platform.outbox.app.OutboxEventRouter(java.util.List.of(new BillingOutboxEvents()));
        var payload = (BillingOutboxEvents.CostObserved) router.decode("COST_OBSERVED", 1, "PROVIDER_COST", saved.observationId(), (String) event.get("payload")).payload();
        assertEquals(saved.observationId(), payload.costObservationId());
        assertEquals("tenant-1", payload.tenantId());
        assertEquals("op-1", payload.operationRef());
        assertEquals(CostType.REPORTED, payload.costType());
        assertEquals("USD", payload.currencyCode());
        assertEquals(new BigDecimal("1999"), payload.amountMinor());

    }

    @Test
    void persistCostWithOutbox_idempotentByKey() {
        ProviderCostObservation first = emissionService.persistCostWithOutbox(
                observation("tenant-1", "idem-cost-dup", CostType.REPORTED, null));
        ProviderCostObservation second = emissionService.persistCostWithOutbox(
                observation("tenant-1", "idem-cost-dup", CostType.REPORTED, null));

        assertEquals(first.observationId(), second.observationId());
        assertEquals(1L, countCost(), "Duplicate idempotency key must yield exactly one cost row");
        assertEquals(1L, countOutbox(), "Outbox idempotency key must suppress duplicate events");
    }

    @Test
    void foreignOrConflictingCostCannotCreateOrReplaceAnEvent() {
        var fact = observation("tenant-1", "same", CostType.REPORTED, "usage");
        var first = emissionService.persistCostWithOutbox(fact);
        assertThrows(IllegalStateException.class, () -> emissionService.persistCostWithOutbox(
                observation("tenant-2", "same", CostType.REPORTED, "usage")));
        assertThrows(IllegalStateException.class, () -> emissionService.persistCostWithOutbox(
                observation("tenant-1", "same", CostType.ESTIMATED, "usage")));
        assertEquals(1L, countCost());
        assertEquals(1L, countOutbox());
        assertEquals(first.observationId(), jdbcTemplate.queryForObject(
                "SELECT aggregate_id FROM infrastructure.outbox_events", String.class));
    }

    @Test
    void transactionRejectsOutboxScopeConflictAndTheSameKeyCanRetry() {
        var fact = observation("tenant-1", "retry", CostType.REPORTED, null);
        try {
            com.example.platform.shared.web.TenantContext.set("tenant-2");
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> emissionService.persistCostWithOutbox(fact));
            assertEquals("Outbox tenant scope mismatch", failure.getMessage());
            assertEquals(0L, countCost());
            assertEquals(0L, countOutbox());
        } finally {
            com.example.platform.shared.web.TenantContext.clear();
        }
        emissionService.persistCostWithOutbox(fact);
        assertEquals(1L, countCost());
        assertEquals(1L, countOutbox());
    }

    @Test
    void persistCostWithOutbox_provenanceFieldsPreserved() {
        ProviderCostObservation saved = emissionService.persistCostWithOutbox(
                observation("tenant-1", "idem-cost-prov", CostType.ESTIMATED, "usg-456"));

        Map<String, Object> reloaded = jdbcTemplate.queryForMap(
                "SELECT * FROM billing.provider_cost_observation WHERE id = ?", saved.observationId());

        assertEquals("ESTIMATED", reloaded.get("cost_type"));
        assertEquals("provider-report", reloaded.get("source"));
        assertEquals("USD", reloaded.get("currency_code"));
        // amount_minor is a bigint column -> JdbcTemplate returns Long; compare by numeric value.
        assertEquals(new BigDecimal("1999"), new BigDecimal(String.valueOf(reloaded.get("amount_minor"))));
        assertEquals("usg-456", reloaded.get("usage_record_id"));
    }

    private long countCost() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM billing.provider_cost_observation", Long.class);
    }

    private long countOutbox() {
        return dsl.fetchCount(DSL.table("infrastructure.outbox_events"));
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfig {

        @Bean
        public DataSource dataSource() {
            return createDataSource(TX_HEAVY_MAX_POOL_SIZE);
        }

        @Bean
        public DataSource transactionAwareDataSource(DataSource dataSource) {
            return new TransactionAwareDataSourceProxy(dataSource);
        }

        @Bean
        public JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        public DSLContext dslContext(DataSource transactionAwareDataSource) {
            return DSL.using(transactionAwareDataSource, SQLDialect.POSTGRES);
        }

        @Bean
        public DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        public PostgresNotificationService postgresNotificationService(JdbcTemplate jdbcTemplate) {
            return new PostgresNotificationService(jdbcTemplate);
        }

        @Bean
        public OutboxEventService outboxEventService(DSLContext dslContext,
                PostgresNotificationService postgresNotificationService) {
            return new OutboxEventService(dslContext, 3, postgresNotificationService, new com.example.platform.outbox.app.OutboxEventRouter(java.util.List.of(new BillingOutboxEvents())));
        }

        @Bean
        public ProviderCostObservationJdbcRepository providerCostObservationJdbcRepository(
                JdbcTemplate jdbcTemplate) {
            return new ProviderCostObservationJdbcRepository(jdbcTemplate);
        }

        @Bean
        public CostObservationEmissionService costObservationEmissionService(
                ProviderCostObservationJdbcRepository providerCostObservationJdbcRepository,
                OutboxEventService outboxEventService) {
            return new CostObservationEmissionService(providerCostObservationJdbcRepository, outboxEventService);
        }
    }
}
