package com.example.platform.billing.api;

import com.example.platform.billing.api.dto.UsageRecordResponse;
import com.example.platform.billing.app.UsageMeteringService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/billing")
public class UsageBillingController {

    private final UsageMeteringService usageMeteringService;
    public UsageBillingController(UsageMeteringService usageMeteringService) {
        this.usageMeteringService = usageMeteringService;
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
