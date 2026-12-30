package com.example.platform.commerce.api;

import com.example.platform.commerce.domain.PurchaseOrderCreatedEvent;
import com.example.platform.commerce.app.CheckoutOrchestrator;
import com.example.platform.shared.web.TenantGuard;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/commerce")
public class CommerceController {
    private final CheckoutOrchestrator checkoutOrchestrator;

    public CommerceController(CheckoutOrchestrator checkoutOrchestrator) {
        this.checkoutOrchestrator = checkoutOrchestrator;
    }

    @GetMapping("/events/recent/{tenantId}")
    public List<PurchaseOrderCreatedEvent> getRecentEvents(
            @PathVariable String tenantId,
            @RequestParam(defaultValue = "10") int limit) {
        TenantGuard.assertSameTenant(tenantId);
        return checkoutOrchestrator.getRecentEvents(tenantId, limit);
    }

    @GetMapping("/revenue/{tenantId}")
    public long getTotalRevenueForTenant(@PathVariable String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        return checkoutOrchestrator.getTotalRevenueForTenant(tenantId);
    }

    @GetMapping("/sessions/active-count/{tenantId}")
    public long getActiveSessionsCount(@PathVariable String tenantId) {
        TenantGuard.assertSameTenant(tenantId);
        return checkoutOrchestrator.getActiveSessionsCount(tenantId);
    }

    @PostMapping("/checkout-sessions/{sessionId}/cancel")
    public PurchaseOrderCreatedEvent cancelCheckout(@PathVariable String sessionId,
            @RequestAttribute(name = "jwt.subject", required = false) String member) {
        TenantGuard.requireTenantId();
        return checkoutOrchestrator.cancelCheckout(sessionId, member);
    }
}
