package com.example.platform.billing.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.billing.domain.PricingModel;
import com.example.platform.billing.domain.PricingRule;
import com.example.platform.billing.domain.PricingTier;
import com.example.platform.billing.domain.RateUsageCommand;
import com.example.platform.billing.domain.RatedUsageRecord;
import com.example.platform.billing.infrastructure.BillableUsageJdbcRepository;
import com.example.platform.billing.infrastructure.CommercialPricingJdbcRepository;
import com.example.platform.billing.infrastructure.RatedUsageJdbcRepository;
import com.example.platform.billing.usage.BillableUsage;
import com.example.platform.billing.usage.MeteringTransformationKind;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.usage.api.ObservedRuntimeUsage;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;
import com.example.platform.usage.api.RuntimeOutcome;
import com.example.platform.usage.api.UsageProvenance;
import com.example.platform.usage.infrastructure.ObservedRuntimeUsageJdbcRepository;
import com.example.platform.usage.api.UsageDimension;
import com.example.platform.usage.api.UsageQuantity;
import com.example.platform.usage.api.UsageUnit;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

class CommercialPricingRatingAuthorityPostgresTest extends PostgresTestContainerSupport {

    private static final Instant EFFECTIVE = Instant.parse("2026-08-29T08:00:00Z");
    // The V1 observation and metering tables are append-only, including in a migrated test database.
    private final String tenant = "rating-" + java.util.UUID.randomUUID();
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static PricingRuleService pricing;
    private static RatingEngine rating;
    private static CommercialPricingJdbcRepository pricingRepository;
    private static BillableUsageJdbcRepository billableRepository;
    private static RatedUsageJdbcRepository ratedRepository;
    private static TestRatingAudit audit;

    @BeforeAll
    static void startDatabase() {
        dataSource = createDataSource();
        TestConfiguration.dataSource = dataSource;
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
        jdbc = context.getBean(JdbcTemplate.class);
        pricing = context.getBean(PricingRuleService.class);
        rating = context.getBean(RatingEngine.class);
        pricingRepository = context.getBean(CommercialPricingJdbcRepository.class);
        billableRepository = context.getBean(BillableUsageJdbcRepository.class);
        ratedRepository = context.getBean(RatedUsageJdbcRepository.class);
        audit = context.getBean(TestRatingAudit.class);
        pricing.saveRule(rule("GLOBAL", "rule-api", "api", 1, 5, "USD",
                EFFECTIVE.minusSeconds(60), null));
    }

    @AfterAll
    static void closeDatabase() {
        if (context != null) context.close();
        closeDataSource(dataSource);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_rated_insert ON billing.rated_usage_record");
        jdbc.execute("DROP FUNCTION IF EXISTS billing.fail_rated_insert_for_test()");
        audit.reset();
    }

    @Test
    void migratedEmptyScheduleIsReadableButMalformedSchedulesCannotBeCharged() {
        var seed = pricing.getPricingRule("price-pro");
        assertEquals(List.of(), seed.tiers());
        assertEquals(new Money(9999, "USD"), seed.unitPrice());
        assertEquals(seed, pricing.requireEffectiveRuleForMeter(tenant, "offering.pro", EFFECTIVE));
        pricing.saveRule(rule(tenant, "broken", "other", 1, 2, "USD", EFFECTIVE, null));
        for (String malformed : List.of("[1]", "1,2", "3,2,1,0", "1,2,3;")) {
            assertEquals(1, jdbc.update("""
                    UPDATE billing.pricing_rule SET tier_config=? WHERE tenant_id=? AND id='broken'
                    """, malformed, tenant));
            assertThrows(IllegalArgumentException.class,
                    () -> pricing.requireEffectiveRuleForMeter(tenant, "other", EFFECTIVE));
            assertEquals("rule-api", pricing.requireEffectiveRuleForMeter(tenant, "api", EFFECTIVE).ruleKey());
        }
        assertEquals(0L, ratedRepository.countByTenant(tenant));
    }

    @Test
    void activeTenantMeterWinsAndAmbiguityNeverFallsBackToGlobal() {
        pricing.saveRule(rule(tenant, "local", "api", 1, 1, "USD", EFFECTIVE, null));
        assertEquals("local", pricing.requireEffectiveRuleForMeter(tenant, "api", EFFECTIVE).ruleKey());
        pricing.saveRule(rule(tenant, "other", "api", 1, 2, "USD", EFFECTIVE, null));
        assertThrows(IllegalStateException.class,
                () -> pricing.requireEffectiveRuleForMeter(tenant, "api", EFFECTIVE));
        assertEquals("rule-api", pricing.requireEffectiveRuleForMeter("tenant-b", "api", EFFECTIVE).ruleKey());
    }

    @Test
    void pricingPersistsExactVersionEffectivityAndTenantOverride() {
        pricing.saveOverride(new com.example.platform.billing.domain.CustomPricingRule(
                "override-a", tenant, "workspace-a", "api", 1,
                new Money(4, "USD"), 1, 4, EFFECTIVE.minusSeconds(30), null,
                "ACTIVE", EFFECTIVE.minusSeconds(30)));

        PricingRuleService.PricingPreviewResult global = pricing.previewPricing(
                new PricingQuoteCommand("tenant-b", null, "api", 3,
                        "rule-api", 1, EFFECTIVE, Map.of()));
        PricingRuleService.PricingPreviewResult overridden = pricing.previewPricing(
                new PricingQuoteCommand(tenant, "workspace-a", "api", 3,
                        "rule-api", 1, EFFECTIVE, Map.of()));

        assertEquals(new Money(15, "USD"), global.amount());
        assertEquals(new Money(9, "USD"), overridden.amount());
        assertEquals(1L, overridden.pricingRuleVersion());
        assertEquals("override-a", overridden.overrideRuleId());
        assertEquals(rule("GLOBAL", "rule-api", "api", 1, 5, "USD",
                        EFFECTIVE.minusSeconds(60), null),
                pricingRepository.findRule("GLOBAL", "rule-api", 1).orElseThrow());
    }

    @Test
    void unknownMeterRuleVersionAndInactiveIntervalFailClosed() {
        assertThrows(IllegalStateException.class, () -> pricing.previewPricing(
                new PricingQuoteCommand(tenant, null, "unknown", 1,
                        "rule-api", 1, EFFECTIVE, Map.of())));
        assertThrows(IllegalStateException.class, () -> pricing.previewPricing(
                new PricingQuoteCommand(tenant, null, "api", 1,
                        "missing", 1, EFFECTIVE, Map.of())));
        assertThrows(IllegalStateException.class, () -> pricing.previewPricing(
                new PricingQuoteCommand(tenant, null, "api", 1,
                        "rule-api", 2, EFFECTIVE, Map.of())));
        assertThrows(IllegalStateException.class, () -> pricing.previewPricing(
                new PricingQuoteCommand(tenant, null, "api", 1,
                        "rule-api", 1, EFFECTIVE.minusSeconds(120), Map.of())));
    }

    @Test
    void discountPersistsExactTenantMeterVersionCurrencyAndEffectivity() {
        var discount = pricing.createDiscountPolicy(tenant, "discount-api", 3,
                "api", "USD", "API discount", "", "PERCENTAGE",
                1, 5, 0, Map.of(), EFFECTIVE.minusSeconds(1), null);

        var quote = pricing.previewPricing(new PricingQuoteCommand(
                tenant, null, "api", 3, "rule-api", 1, EFFECTIVE, Map.of()));

        assertEquals(new Money(12, "USD"), quote.amount());
        assertEquals(discount,
                pricingRepository.findDiscount(tenant, "discount-api", 3).orElseThrow());
    }

    @Test
    void tierConfigurationPersistsExactlyAndUsesCumulativeThresholds() {
        PricingRule tiered = new PricingRule("tier-rule", "GLOBAL", "tiered-api", 4,
                "Tiered API", "", PricingModel.USAGE_BASED, "tier-api",
                new Money(0, "USD"), List.of(
                        new PricingTier(100, 10, 0), new PricingTier(1_000, 5, 0)),
                "ACTIVE", EFFECTIVE.minusSeconds(1), null,
                EFFECTIVE.minusSeconds(1), EFFECTIVE.minusSeconds(1));
        pricing.saveRule(tiered);

        assertEquals(tiered,
                pricingRepository.findRule("GLOBAL", "tiered-api", 4).orElseThrow());
        assertEquals(new Money(1_250, "USD"), pricing.previewPricing(new PricingQuoteCommand(
                tenant, null, "tier-api", 150, "tiered-api", 4, EFFECTIVE, Map.of())).amount());
    }

    @Test
    void ratingExactReplayPersistsCompleteProvenance() {
        BillableUsage usage = billableRepository.append(usage(tenant, "bill-1", 3));
        RateUsageCommand command = new RateUsageCommand(
                usage, "rule-api", 1, "rate-command-1", EFFECTIVE, "trace-rate");

        RatedUsageRecord first = rating.rate(command);
        RatedUsageRecord replay = rating.rate(command);

        assertEquals(first, replay);
        assertEquals(new Money(15, "USD"), first.amount());
        assertEquals(3L, first.quantityBaseUnits());
        assertEquals(1L, first.pricingRuleVersion());
        assertEquals("bill-1", first.billableUsageId());
        assertEquals(1L, ratedRepository.countByTenant(tenant));
        assertEquals(1, audit.calls);
    }

    @Test
    void ratingMismatchTenantIsolationCurrencyAndOverflowFailClosed() {
        BillableUsage usage = billableRepository.append(usage(tenant, "bill-2", 3));
        RateUsageCommand first = new RateUsageCommand(
                usage, "rule-api", 1, "same-key", EFFECTIVE, "trace-rate");
        rating.rate(first);
        assertThrows(IllegalStateException.class, () -> rating.rate(new RateUsageCommand(
                usage(tenant, "different", 3), "rule-api", 1,
                "same-key", EFFECTIVE, "trace-rate")));
        assertEquals(0L, ratedRepository.countByTenant("tenant-b"));

        pricing.saveRule(rule("GLOBAL", "eur-rule", "eur", 1, 2, "EUR",
                EFFECTIVE.minusSeconds(1), null));
        BillableUsage wrongMeter = billableRepository.append(usage(tenant, "bill-eur", 1));
        assertThrows(IllegalStateException.class, () -> rating.rate(new RateUsageCommand(
                wrongMeter, "eur-rule", 1, "currency-mismatch", EFFECTIVE, "trace")));

        pricing.saveRule(rule(tenant, "overflow-rule", "api", 1, Long.MAX_VALUE, "USD",
                EFFECTIVE.minusSeconds(1), null));
        assertThrows(ArithmeticException.class, () -> rating.rate(new RateUsageCommand(
                usage, "overflow-rule", 1, "overflow", EFFECTIVE, "trace")));
    }

    @Test
    void concurrentDuplicateRatingCreatesOneRecord() throws Exception {
        BillableUsage usage = billableRepository.append(usage(tenant, "bill-concurrent", 3));
        RateUsageCommand command = new RateUsageCommand(
                usage, "rule-api", 1, "concurrent-rate", EFFECTIVE, "trace-rate");

        List<RatedUsageRecord> results = concurrently(12, () -> rating.rate(command));

        assertEquals(1, results.stream().distinct().count());
        assertEquals(1L, ratedRepository.countByTenant(tenant));
        assertEquals(1, audit.calls);
    }

    @Test
    void ratingPersistenceAndAuditFailuresRollBack() {
        BillableUsage usage = billableRepository.append(usage(tenant, "bill-rollback", 3));
        jdbc.execute("""
                CREATE FUNCTION billing.fail_rated_insert_for_test() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'rated persistence failure'; END; $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_rated_insert BEFORE INSERT ON billing.rated_usage_record
                FOR EACH ROW EXECUTE FUNCTION billing.fail_rated_insert_for_test()
                """);
        assertThrows(RuntimeException.class, () -> rating.rate(new RateUsageCommand(
                usage, "rule-api", 1, "persist-fail", EFFECTIVE, "trace")));
        assertEquals(0, audit.calls);
        jdbc.execute("DROP TRIGGER fail_rated_insert ON billing.rated_usage_record");
        jdbc.execute("DROP FUNCTION billing.fail_rated_insert_for_test()");

        audit.fail = true;
        assertThrows(IllegalStateException.class, () -> rating.rate(new RateUsageCommand(
                usage, "rule-api", 1, "audit-fail", EFFECTIVE, "trace")));
        assertEquals(0L, ratedRepository.countByTenant(tenant));
    }

    private static PricingRule rule(String tenantId, String id, String meter, long version,
                                    long unitPriceMinor, String currency,
                                    Instant effectiveFrom, Instant effectiveTo) {
        return new PricingRule(id, tenantId, id, version, id, "", PricingModel.USAGE_BASED,
                meter, new Money(unitPriceMinor, currency), List.of(), "ACTIVE",
                effectiveFrom, effectiveTo, EFFECTIVE.minusSeconds(60), EFFECTIVE.minusSeconds(60));
    }

    private static BillableUsage usage(String tenant, String id, long quantity) {
        UsageQuantity exact = new UsageQuantity(quantity, UsageUnit.COUNT);
        var actor = new CanonicalActorRef("user-1", "USER");
        var observation = new ObservedRuntimeUsageJdbcRepository(jdbc).append(new ObservedRuntimeUsage(
                "observed-" + id, tenant, "project", actor, OperationRef.of(id, "attempt-1"),
                "execution-" + id, new ProviderRef("provider-1"), "api", UsageDimension.REQUEST,
                exact, RuntimeOutcome.SUCCEEDED, EFFECTIVE, EFFECTIVE, EFFECTIVE,
                UsageProvenance.REPORTED, "test", "source-" + id, "trace-" + id, "observe-" + id));
        return new BillableUsage(id, tenant, actor,
                observation.observedUsageId(), UsageDimension.REQUEST, exact, "api",
                UsageDimension.REQUEST, exact, "meter-rule", "v1",
                MeteringTransformationKind.IDENTITY, "identity", EFFECTIVE, EFFECTIVE,
                "bill-idem-" + id, "trace-bill", "observed-" + id);
    }

    private static <T> List<T> concurrently(int workers, java.util.concurrent.Callable<T> action)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new java.util.ArrayList<>();
            for (int index = 0; index < workers; index++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return action.call();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            List<T> results = new java.util.ArrayList<>();
            for (Future<T> future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {
        static DataSource dataSource;

        @Bean DataSource dataSource() { return dataSource; }
        @Bean JdbcTemplate jdbcTemplate() { return new JdbcTemplate(dataSource); }
        @Bean PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
        @Bean CommercialPricingJdbcRepository pricingRepository(JdbcTemplate jdbc) {
            return new CommercialPricingJdbcRepository(jdbc);
        }
        @Bean BillableUsageJdbcRepository billableRepository(JdbcTemplate jdbc) {
            return new BillableUsageJdbcRepository(jdbc);
        }
        @Bean RatedUsageJdbcRepository ratedRepository(JdbcTemplate jdbc) {
            return new RatedUsageJdbcRepository(jdbc);
        }
        @Bean TestRatingAudit audit() { return new TestRatingAudit(); }
        @Bean PricingRuleService pricing(CommercialPricingJdbcRepository repository) {
            return new PricingRuleService(repository);
        }
        @Bean RatingEngine rating(CommercialPricingJdbcRepository pricingRepository,
                                  RatedUsageJdbcRepository ratedRepository,
                                  TestRatingAudit audit) {
            return new RatingEngine(pricingRepository, ratedRepository, audit);
        }
    }

    static class TestRatingAudit implements RatedUsageAuditPort {
        volatile int calls;
        volatile boolean fail;

        @Override
        public synchronized void record(RatedUsageRecord record) {
            if (fail) throw new IllegalStateException("rating audit failure");
            calls++;
        }

        void reset() { calls = 0; fail = false; }
    }
}
