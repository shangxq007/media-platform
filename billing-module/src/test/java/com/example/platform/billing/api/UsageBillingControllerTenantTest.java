package com.example.platform.billing.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.billing.api.dto.*;
import com.example.platform.billing.app.*;
import com.example.platform.billing.domain.PricingModel;
import com.example.platform.billing.domain.PricingRule;
import com.example.platform.billing.infrastructure.CommercialPricingJdbcRepository;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UsageBillingControllerTenantTest {

    @Mock
    private UsageMeteringService usageMeteringService;

    @Mock
    private BillingLedgerService billingLedgerService;

    @Mock
    private CommercialPricingJdbcRepository prices;

    private UsageBillingController controller;

    @BeforeEach
    void setUp() {
        controller = new UsageBillingController(usageMeteringService,
                billingLedgerService, new PricingRuleService(prices));
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void quoteUsesOneEffectiveRuleForThePriceModelAndVersion() {
        TenantContext.set("tenant-a");
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        long version = 4_000_000_001L;
        var rule = new PricingRule("rate-id", "tenant-a", "rate", version, "time", "",
                PricingModel.TIME_BASED, "render", new Money(7, "EUR"), List.of(),
                "ACTIVE", at, null, at, at);
        when(prices.findEffectiveRule("tenant-a", "rate", version, at))
                .thenReturn(Optional.of(rule));
        var response = controller.quote(new QuoteRequest(null, null, "render", 3, "SECOND",
                "rate", version, at));
        assertEquals(new QuoteResponse("tenant-a", "render", 3, "SECOND", 21,
                "EUR", "TIME_BASED", "rate-id", version), response);
        verify(prices).findEffectiveRule("tenant-a", "rate", version, at);
    }

    @Test
    void quoteRejectsForeignTenantBeforeReadingRates() {
        TenantContext.set("tenant-a");
        var request = new QuoteRequest("tenant-b", null, "render", 1, "SECOND",
                "rate", 1L, Instant.EPOCH);
        assertThrows(SecurityException.class, () -> controller.quote(request));
        verifyNoInteractions(prices);
    }

    @Test
    void listUsageUsesTenantContext() {
        TenantContext.set("tenant-a");
        when(usageMeteringService.getBillableUsage("tenant-a", null))
                .thenReturn(List.of());

        controller.listUsage(null, null);

        verify(usageMeteringService).getBillableUsage("tenant-a", null);
        verify(usageMeteringService, never()).getBillableUsage("tenant-b", null);
    }

    @Test
    void listUsageRejectsMismatchedTenantId() {
        TenantContext.set("tenant-a");
        assertThrows(SecurityException.class,
                () -> controller.listUsage("tenant-b", null));
    }

    @Test
    void listUsageRejectsWithoutTenantContext() {
        TenantContext.clear();
        assertThrows(IllegalArgumentException.class,
                () -> controller.listUsage(null, null));
    }

    @Test
    void getLedgerUsesTenantContext() {
        TenantContext.set("tenant-a");
        when(billingLedgerService.getLedger("tenant-a"))
                .thenReturn(List.of());

        controller.getLedger(null);

        verify(billingLedgerService).getLedger("tenant-a");
        verify(billingLedgerService, never()).getLedger("tenant-b");
    }

    @Test
    void getLedgerRejectsMismatchedTenantId() {
        TenantContext.set("tenant-a");
        assertThrows(SecurityException.class,
                () -> controller.getLedger("tenant-b"));
    }

    @Test
    void fakeRequestParamTenantIdDoesNotChangeTenant() {
        TenantContext.set("tenant-a");
        assertThrows(SecurityException.class,
                () -> controller.listUsage("tenant-b", "render"));
    }
}
