package com.example.platform.billing.api;

import com.example.platform.billing.api.dto.*;
import com.example.platform.billing.app.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/billing")
public class UsageBillingController {

    private final UsageMeteringService usageMeteringService;
    private final BillingLedgerService billingLedgerService;
    private final PricingRuleService pricingRuleService;

    public UsageBillingController(UsageMeteringService usageMeteringService,
                                   BillingLedgerService billingLedgerService,
                                   PricingRuleService pricingRuleService) {
        this.usageMeteringService = usageMeteringService;
        this.billingLedgerService = billingLedgerService;
        this.pricingRuleService = pricingRuleService;
    }

    @PostMapping("/quote")
    public QuoteResponse quote(@RequestBody QuoteRequest request) {
        String tenantId = resolveTenantId(request.tenantId());
        PricingRuleService.PricingPreviewResult preview = pricingRuleService.previewPricing(
                new PricingQuoteCommand(tenantId, null, request.meterKey(),
                        request.quantityBaseUnits(), request.pricingRuleKey(),
                        request.pricingRuleVersion(), request.pricedAt(), Map.of()));
        return new QuoteResponse(
                tenantId, request.meterKey(), request.quantityBaseUnits(),
                request.unit(), preview.estimatedAmountMinor(), preview.currencyCode(),
                preview.pricingModel().name(), preview.pricingRuleId(), preview.pricingRuleVersion());
    }

    @GetMapping("/usage")
    public List<UsageRecordResponse> listUsage(
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String meterKey) {
        String effectiveTenant = resolveTenantId(tenantId);
        return usageMeteringService.getBillableUsage(effectiveTenant, meterKey).stream()
                .map(r -> new UsageRecordResponse(
                        r.billableUsageId(), r.tenantId(), r.billableMeter(),
                        r.billableQuantity().baseUnits(), r.billableQuantity().unit().name(),
                        r.meteredAt()))
                .toList();
    }

    @GetMapping("/ledger")
    public List<BillingLedgerResponse> getLedger(@RequestParam(required = false) String tenantId) {
        String effectiveTenant = resolveTenantId(tenantId);
        return billingLedgerService.getLedger(effectiveTenant).stream()
                .map(e -> new BillingLedgerResponse(
                        e.entryId(), e.tenantId(), e.workspaceId(),
                        e.userId(), e.entryType(), e.amountMinor(),
                        e.currencyCode(), e.referenceType(), e.referenceId(),
                        e.description(), e.createdAt()))
                .toList();
    }

    private String resolveTenantId(String requestedTenantId) {
        String contextTenant = com.example.platform.shared.web.TenantContext.get();
        if (contextTenant == null || contextTenant.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }
        if (requestedTenantId != null && !requestedTenantId.isBlank()
                && !requestedTenantId.equals(contextTenant)) {
            throw new SecurityException("Tenant ID does not match authenticated tenant");
        }
        return contextTenant;
    }

}
