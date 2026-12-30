package com.example.platform.billing.app;

import com.example.platform.billing.domain.PricingModel;
import com.example.platform.billing.domain.SubscriptionCommand;
import com.example.platform.billing.domain.SubscriptionCommandType;
import com.example.platform.billing.domain.SubscriptionContractRole;
import com.example.platform.billing.infrastructure.BillingLedgerJdbcRepository;
import com.example.platform.billing.infrastructure.SubscriptionJdbcRepository;
import com.example.platform.billing.infrastructure.BillableUsageJdbcRepository;
import com.example.platform.billing.infrastructure.CommercialPricingJdbcRepository;
import com.example.platform.billing.usage.MeterUsageCommand;
import com.example.platform.billing.usage.MeteringRule;
import com.example.platform.billing.usage.MeteringRuleRegistry;
import com.example.platform.billing.usage.MeteringTransformationKind;
import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.usage.api.ObservedRuntimeUsage;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;
import com.example.platform.usage.api.RuntimeOutcome;
import com.example.platform.usage.api.UsageDimension;
import com.example.platform.usage.api.UsageProvenance;
import com.example.platform.usage.api.UsageQuantity;
import com.example.platform.usage.api.UsageUnit;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.usage.infrastructure.ObservedRuntimeUsageJdbcRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.time.Instant;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;

import static org.junit.jupiter.api.Assertions.*;

class BillingCycleServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private final String tenant = "cycle-" + java.util.UUID.randomUUID();
    private final PrincipalRef principal = PrincipalRef.tenantScoped(tenant, PrincipalType.USER, "u1");
    private SubscriptionBillingService subscriptionBillingService;
    private UsageMeteringService usageMeteringService;
    private PricingRuleService pricingRuleService;
    private ObservedRuntimeUsageJdbcRepository observations;
    private MeteringRuleRegistry meteringRules;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        var jdbc = new JdbcTemplate(dataSource);
        new PricingRuleService(new CommercialPricingJdbcRepository(jdbc)).createPricingRule(
                "render_overage", "Render", "", PricingModel.USAGE_BASED,
                "DURATION", 10L, "USD", null, null, null);
        assertEquals(1, jdbc.update("""
                INSERT INTO billing.subscription_plan
                    (id, plan_key, name, description, billing_interval, base_price_minor, currency_code, included_quota)
                VALUES ('cycle-id', 'cycle-plan', 'Pro', '', 'MONTHLY', 9999, 'USD', '{"DURATION":100}')
                """));
    }

    @AfterAll
    static void closeDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        var jdbc = new JdbcTemplate(dataSource);
        subscriptionBillingService = new SubscriptionBillingService(new SubscriptionJdbcRepository(jdbc));
        observations = new ObservedRuntimeUsageJdbcRepository(jdbc);
        meteringRules = new MeteringRuleRegistry();
        meteringRules.register(new MeteringRule(
                "cycle-duration", "v1", UsageDimension.DURATION, UsageUnit.SECONDS,
                "DURATION", UsageDimension.DURATION, UsageUnit.SECONDS,
                1, 1, 1, MeteringTransformationKind.IDENTITY, "identity seconds"));
        usageMeteringService = new UsageMeteringService(
                observations, new BillableUsageJdbcRepository(jdbc), meteringRules, usage -> {});
        pricingRuleService = new PricingRuleService(new CommercialPricingJdbcRepository(jdbc));
        subscriptionBillingService.execute(new SubscriptionCommand(
                SubscriptionCommandType.CREATE, principal, tenant + "-contract", "cycle-plan",
                "cycle-plan", 30, SubscriptionContractRole.BASE, 0, "cycle-create",
                "test", "cycle", "trace-cycle", Instant.now()));
    }

    @Test
    void historicalOverageCanBePricedAndReopenedWithoutAnotherDebit() {
        var history = ledger().writeEntry(tenant, null, "u1", "CHARGE",
                500L, "USD", "USAGE_CYCLE", "DURATION", "Overage DURATION: 50 units");
        meterUsage(150, "cycle-150");
        var preview = quoteObservedOverage(150);
        assertEquals(50L, preview.quantityBaseUnits());
        assertEquals(500L, preview.estimatedAmountMinor());
        assertEquals(history.amountMinor(), preview.estimatedAmountMinor());
        assertEquals(history.currencyCode(), preview.currencyCode());
        assertEquals(principal, history.principal());
        assertEquals(history, ledger().writeEntry(tenant, null, "u1", "CHARGE",
                500L, "USD", "USAGE_CYCLE", "DURATION", "Overage DURATION: 50 units"));
        assertEquals(java.util.List.of(history), ledger().getLedger(tenant));
        assertNull(ledger().getEntry("other", history.entryId()));
        assertNoWalletMovement();
    }

    @Test
    void noChargeWhenWithinIncludedQuota() {
        meterUsage(50, "cycle-50");
        var preview = quoteObservedOverage(50);
        assertEquals(0L, preview.quantityBaseUnits());
        assertEquals(0L, preview.estimatedAmountMinor());
        assertTrue(ledger().getLedger(tenant).isEmpty());
        assertNoWalletMovement();
    }

    private PricingRuleService.PricingPreviewResult quoteObservedOverage(long expectedSeconds) {
        var usage = usageMeteringService.getBillableUsage(tenant, "DURATION");
        assertEquals(1, usage.size());
        var observation = usage.get(0);
        assertEquals(new CanonicalActorRef("u1", "USER"), observation.principalRef());
        assertEquals(expectedSeconds, observation.billableQuantity().baseUnits());
        var quota = subscriptionBillingService.getEffectiveIncludedQuota(principal);
        assertEquals(Map.of("DURATION", 100L), quota);
        assertTrue(subscriptionBillingService.getEffectiveIncludedQuota(
                PrincipalRef.tenantScoped(tenant, PrincipalType.USER, "other")).isEmpty());
        long extra = Math.max(0, observation.billableQuantity().baseUnits() - quota.get("DURATION"));
        var now = Instant.now();
        var rule = pricingRuleService.requireEffectiveRuleForMeter(tenant, "DURATION", now);
        return pricingRuleService.previewPricing(new PricingQuoteCommand(
                tenant, null, "DURATION", extra, rule.ruleKey(), rule.version(), now, Map.of()));
    }

    private BillingLedgerService ledger() {
        return new BillingLedgerService(new BillingLedgerJdbcRepository(new JdbcTemplate(dataSource)));
    }

    private void assertNoWalletMovement() {
        assertEquals(0, new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM billing.credit_transaction WHERE tenant_id = ?", Integer.class, tenant));
    }

    private void meterUsage(long seconds, String key) {
        Instant now = Instant.parse("2026-08-29T08:00:00Z");
        ObservedRuntimeUsage observation = observations.append(ObservedRuntimeUsage.observe(
                tenant, "project-1", new CanonicalActorRef("u1", "USER"),
                OperationRef.of("operation-" + key, "attempt-1"), "execution-" + key,
                new ProviderRef("provider-1"), "render", UsageDimension.DURATION,
                UsageQuantity.fromBaseUnits(seconds, UsageUnit.SECONDS),
                RuntimeOutcome.SUCCEEDED, now, now, now, UsageProvenance.REPORTED,
                "test", "source-" + key, "trace-" + key, key));
        usageMeteringService.meter(new MeterUsageCommand(
                tenant, observation.observedUsageId(), "cycle-duration", "v1",
                now, "meter-" + key));
    }
}
