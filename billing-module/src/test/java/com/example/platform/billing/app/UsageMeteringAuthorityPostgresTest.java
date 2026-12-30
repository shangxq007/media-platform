package com.example.platform.billing.app;

import static com.example.platform.billing.ConcurrentCalls.concurrently;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.billing.api.UsageBillingController;
import com.example.platform.billing.infrastructure.BillableUsageJdbcRepository;
import com.example.platform.shared.web.TenantContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.example.platform.billing.usage.BillableUsage;
import com.example.platform.billing.usage.BillableUsageAuditPort;
import com.example.platform.billing.usage.MeterUsageCommand;
import com.example.platform.billing.usage.MeteringRule;
import com.example.platform.billing.usage.MeteringRuleRegistry;
import com.example.platform.billing.usage.MeteringTransformationKind;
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
import com.example.platform.usage.infrastructure.ObservedRuntimeUsageJdbcRepository;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class UsageMeteringAuthorityPostgresTest extends PostgresTestContainerSupport {

    private static final Instant OCCURRED = Instant.parse("2026-08-29T08:00:00Z");
    private static final Instant METERED = Instant.parse("2026-08-29T08:01:00Z");

    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static UsageMeteringService service;
    private static ObservedRuntimeUsageJdbcRepository observations;
    private static BillableUsageJdbcRepository billable;
    private static MeteringRuleRegistry rules;
    private static TestAudit audit;

    @BeforeAll
    static void createSchema() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        TestConfiguration.dataSource = dataSource;
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
        jdbc = context.getBean(JdbcTemplate.class);
        service = context.getBean(UsageMeteringService.class);
        observations = context.getBean(ObservedRuntimeUsageJdbcRepository.class);
        billable = context.getBean(BillableUsageJdbcRepository.class);
        rules = context.getBean(MeteringRuleRegistry.class);
        audit = context.getBean(TestAudit.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (context != null) {
            context.close();
        }
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_billable_insert ON billing.billable_usage");
        jdbc.execute("DROP FUNCTION IF EXISTS fail_billable_insert_for_test()");
        jdbc.execute("TRUNCATE TABLE billing.rated_usage_record, billing.billable_usage, billing.observed_runtime_usage");
        rules.clear();
        rules.register(millisecondsToSeconds("runtime-duration", "v1"));
        audit.reset();
    }

    @Test
    void usageReadFiltersByMeterAndPreservesTheBilledUnitInsteadOfTheDimension() throws Exception {
        rules.register(new MeteringRule("preview-duration", "v1", UsageDimension.DURATION,
                UsageUnit.MILLISECONDS, "preview_seconds", UsageDimension.DURATION, UsageUnit.SECONDS,
                1, 1_000, 1, MeteringTransformationKind.ROUND_UP_INCREMENT, "preview seconds"));
        var render = observations.append(observation("meter-render", 1_501));
        var preview = observations.append(observation("meter-preview", 500));
        var billed = service.meter(command(render, "runtime-duration", "v1"));
        service.meter(command(preview, "preview-duration", "v1"));
        assertThrows(IllegalArgumentException.class, () -> service.getBillableUsage(" ", null));
        var mvc = MockMvcBuilders.standaloneSetup(new UsageBillingController(service,
                org.mockito.Mockito.mock(BillingLedgerService.class),
                org.mockito.Mockito.mock(PricingRuleService.class))).build();
        TenantContext.set("tenant-a");
        try {
            mvc.perform(get("/api/billing/usage")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2));
            mvc.perform(get("/api/billing/usage").param("meterKey", "render_seconds"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].recordId").value(billed.billableUsageId()))
                    .andExpect(jsonPath("$[0].meterKey").value("render_seconds"))
                    .andExpect(jsonPath("$[0].quantity").value(2))
                    .andExpect(jsonPath("$[0].unit").value("SECONDS"));
            mvc.perform(get("/api/billing/usage").param("meterKey", "DURATION"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        } finally {
            TenantContext.clear();
        }
        assertEquals(2L, billableCount());
        assertEquals(2L, audit.successfulCalls);
    }

    @Test
    void firstMeteringResultAndRetryShareTheStoredTimestamp() {
        var fact = observations.append(observation("precision", 1_501));
        var command = new MeterUsageCommand("tenant-a", fact.observedUsageId(),
                "runtime-duration", "v1", METERED.plusNanos(750), "trace-meter");
        var first = service.meter(command);
        assertEquals(METERED.plusNanos(1_000), first.meteredAt());
        assertEquals(first, service.meter(command));
        assertEquals(1L, billableCount());
        assertEquals(1L, audit.successfulCalls);
    }

    @Test
    void deterministicMeteringExactReplayReturnsOneBillableRow() {
        ObservedRuntimeUsage observation = observations.append(observation("observation-key", 1_501));
        MeterUsageCommand command = command(observation, "runtime-duration", "v1");

        BillableUsage first = service.meter(command);
        BillableUsage replay = service.meter(command);

        assertEquals(first, replay);
        assertEquals(1L, billableCount());
        assertEquals(1L, audit.successfulCalls);
        assertEquals(2L, first.billableQuantity().baseUnits());
        assertEquals(UsageUnit.SECONDS, first.billableQuantity().unit());
    }

    @Test
    void sameKeyWithDifferentObservationRuleVersionOrOutputFailsClosed() {
        ObservedRuntimeUsage observation = observations.append(observation("mismatch-key", 1_501));
        BillableUsage saved = service.meter(command(observation, "runtime-duration", "v1"));
        List<BillableUsage> mismatches = List.of(
                copy(saved, "different-observation", saved.meteringRuleId(),
                        saved.meteringRuleVersion(), saved.billableQuantity()),
                copy(saved, saved.observedUsageId(), "different-rule",
                        saved.meteringRuleVersion(), saved.billableQuantity()),
                copy(saved, saved.observedUsageId(), saved.meteringRuleId(),
                        "different-version", saved.billableQuantity()),
                copy(saved, saved.observedUsageId(), saved.meteringRuleId(),
                        saved.meteringRuleVersion(),
                        UsageQuantity.fromBaseUnits(3, UsageUnit.SECONDS)));

        assertAll(mismatches.stream().map(mismatch -> () -> {
            IllegalStateException failure = assertThrows(
                    IllegalStateException.class, () -> billable.append(mismatch));
            assertEquals("Idempotency key reused with different billable usage payload",
                    failure.getMessage());
        }));
        assertEquals(1L, billableCount());
    }

    @Test
    void ruleVersionTransformationAndProvenanceRoundTrip() {
        ObservedRuntimeUsage observation = observations.append(observation("lineage-key", 1_501));
        BillableUsage saved = service.meter(command(observation, "runtime-duration", "v1"));
        BillableUsage loaded = billable.findByTenantAndId(
                "tenant-a", saved.billableUsageId()).orElseThrow();

        assertEquals(saved, loaded);
        assertEquals("runtime-duration", loaded.meteringRuleId());
        assertEquals("v1", loaded.meteringRuleVersion());
        assertEquals(MeteringTransformationKind.ROUND_UP_INCREMENT,
                loaded.transformationKind());
        assertTrue(loaded.transformationDetails().contains("numerator=1"));
        assertTrue(loaded.transformationDetails().contains("denominator=1000"));
        assertEquals(observation.occurredAt(), loaded.sourceObservationTimestamp());
        assertTrue(loaded.provenanceReference().contains(observation.observedUsageId()));
    }

    @Test
    void concurrentDuplicateMeteringCreatesOneRow() throws Exception {
        ObservedRuntimeUsage observation = observations.append(observation("concurrent-key", 1_501));
        MeterUsageCommand command = command(observation, "runtime-duration", "v1");

        List<BillableUsage> results = concurrently(12, 30, ignored -> service.meter(command));

        assertEquals(1, results.stream().distinct().count());
        assertEquals(1L, billableCount());
        assertEquals(1L, audit.successfulCalls);
    }

    @Test
    void unknownMissingOrMismatchedRuleDataFailsClosed() {
        ObservedRuntimeUsage observation = observations.append(observation("rule-key", 1_501));

        assertThrows(IllegalStateException.class,
                () -> service.meter(command(observation, "unknown", "v1")));
        assertThrows(IllegalArgumentException.class,
                () -> new MeterUsageCommand("tenant-a", observation.observedUsageId(),
                        "runtime-duration", " ", METERED, "trace-meter"));
        assertThrows(NullPointerException.class,
                () -> new MeteringRule("missing-unit", "v1", UsageDimension.DURATION, null,
                        "meter", UsageDimension.DURATION, UsageUnit.SECONDS,
                        1, 1_000, 1, MeteringTransformationKind.ROUND_UP_INCREMENT,
                        "missing unit"));

        rules.register(new MeteringRule(
                "wrong-mapping", "v1", UsageDimension.TOKEN_INPUT, UsageUnit.TOKEN,
                "render_seconds", UsageDimension.DURATION, UsageUnit.SECONDS,
                1, 1, 1, MeteringTransformationKind.IDENTITY, "wrong source"));
        assertThrows(IllegalStateException.class,
                () -> service.meter(command(observation, "wrong-mapping", "v1")));
        assertEquals(0L, billableCount());
    }

    @Test
    void observationPersistenceFailureCannotCreateBillableUsage() {
        assertThrows(IllegalStateException.class,
                () -> service.meter(new MeterUsageCommand(
                        "tenant-a", "missing-observation", "runtime-duration", "v1",
                        METERED, "trace-meter")));
        assertEquals(0L, billableCount());
        assertEquals(0L, audit.successfulCalls);
    }

    @Test
    void meteringCannotReadObservationAcrossTenantBoundary() {
        ObservedRuntimeUsage observation = observations.append(observation("tenant-isolation", 10));

        assertThrows(IllegalStateException.class, () -> service.meter(new MeterUsageCommand(
                "tenant-b", observation.observedUsageId(), "runtime-duration", "v1",
                METERED, "trace-cross-tenant")));

        assertEquals(0L, billableCount());
        assertTrue(billable.findByTenant("tenant-b", null).isEmpty());
    }

    @Test
    void billableAuditFailureRollsBackInsertedBillableRow() {
        ObservedRuntimeUsage observation = observations.append(observation("audit-key", 1_501));
        audit.fail = true;

        var failure = assertThrows(RuntimeException.class,
                () -> service.meter(command(observation, "runtime-duration", "v1")));
        assertEquals("forced billable audit failure", failure.getMessage());
        assertEquals(0L, billableCount());
        assertEquals(0L, audit.successfulCalls);
    }

    @Test
    void billablePersistenceFailureCannotCreateAuditOrPartialState() {
        ObservedRuntimeUsage observation = observations.append(observation("persist-key", 1_501));
        jdbc.execute("""
                CREATE FUNCTION fail_billable_insert_for_test() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'forced billable failure'; END;
                $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_billable_insert BEFORE INSERT ON billing.billable_usage
                FOR EACH ROW EXECUTE FUNCTION fail_billable_insert_for_test()
                """);

        var failure = assertThrows(org.springframework.dao.DataAccessException.class,
                () -> service.meter(command(observation, "runtime-duration", "v1")));
        assertTrue(failure.getMostSpecificCause().getMessage().contains("forced billable failure"));

        assertEquals(0L, billableCount());
        assertEquals(0L, audit.successfulCalls);
    }

    private static ObservedRuntimeUsage observation(String idempotencyKey, long quantity) {
        return ObservedRuntimeUsage.observe(
                "tenant-a", "project-a", new CanonicalActorRef("user-a", "USER"),
                OperationRef.of("operation-a", "attempt-a"), "execution-a",
                new ProviderRef("provider-a"), "capability-a", UsageDimension.DURATION,
                UsageQuantity.fromBaseUnits(quantity, UsageUnit.MILLISECONDS),
                RuntimeOutcome.SUCCEEDED, OCCURRED, OCCURRED.plusSeconds(1),
                OCCURRED.plusSeconds(2), UsageProvenance.REPORTED, "runtime",
                "source-ref-a", "trace-observation", idempotencyKey);
    }

    private static MeterUsageCommand command(
            ObservedRuntimeUsage observation, String ruleId, String version) {
        return new MeterUsageCommand(
                observation.tenantId(), observation.observedUsageId(), ruleId, version,
                METERED, "trace-meter");
    }

    private static MeteringRule millisecondsToSeconds(String id, String version) {
        return new MeteringRule(
                id, version, UsageDimension.DURATION, UsageUnit.MILLISECONDS,
                "render_seconds", UsageDimension.DURATION, UsageUnit.SECONDS,
                1, 1_000, 1, MeteringTransformationKind.ROUND_UP_INCREMENT,
                "ceil milliseconds to whole seconds");
    }

    private static BillableUsage copy(
            BillableUsage source,
            String observedUsageId,
            String ruleId,
            String ruleVersion,
            UsageQuantity output) {
        return new BillableUsage(
                "bu-different", source.tenantId(), source.principalRef(), observedUsageId,
                source.observedDimension(), source.observedQuantity(), source.billableMeter(),
                source.billableDimension(), output, ruleId, ruleVersion,
                source.transformationKind(), source.transformationDetails(),
                source.sourceObservationTimestamp(), source.meteredAt(), source.idempotencyKey(),
                source.traceId(), source.provenanceReference());
    }

    private static long billableCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM billing.billable_usage", Long.class);
    }

    static final class TestAudit implements BillableUsageAuditPort {
        private volatile boolean fail;
        private volatile long successfulCalls;

        @Override
        public synchronized void recordMetered(BillableUsage usage) {
            if (fail) {
                throw new RuntimeException("forced billable audit failure");
            }
            successfulCalls++;
        }

        void reset() {
            fail = false;
            successfulCalls = 0;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TestConfiguration {
        private static DataSource dataSource;

        @Bean DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean ObservedRuntimeUsageJdbcRepository observations(JdbcTemplate template) {
            return new ObservedRuntimeUsageJdbcRepository(template);
        }
        @Bean BillableUsageJdbcRepository billable(JdbcTemplate template) {
            return new BillableUsageJdbcRepository(template);
        }
        @Bean MeteringRuleRegistry rules() { return new MeteringRuleRegistry(); }
        @Bean TestAudit audit() { return new TestAudit(); }
        @Bean UsageMeteringService service(
                ObservedRuntimeUsageJdbcRepository observations,
                BillableUsageJdbcRepository billable,
                MeteringRuleRegistry rules,
                TestAudit audit) {
            return new UsageMeteringService(observations, billable, rules, audit);
        }
    }
}
