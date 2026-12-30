package com.example.platform.commerce.app;

import com.example.platform.commerce.domain.CheckoutSession;
import com.example.platform.commerce.infrastructure.CheckoutSessionRepository;
import com.example.platform.commerce.infrastructure.PurchaseOrderRepository;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CheckoutOrchestratorBusinessLifecycleTest {
    private final CheckoutSessionRepository sessions = mock(CheckoutSessionRepository.class);
    private final PurchaseOrderRepository orders = mock(PurchaseOrderRepository.class);
    private final PurchaseFulfillmentPort fulfillment = mock(PurchaseFulfillmentPort.class);
    private final CheckoutOrchestrator service = new CheckoutOrchestrator(CatalogTestFixtures.catalog(),
            mock(CommerceCartService.class), sessions, orders, fulfillment, new SimpleMeterRegistry());

    @AfterEach void clear() { TenantContext.clear(); }

    @Test void cancellationUsesOnlyTheOwnedPendingSession() {
        var item = CatalogTestFixtures.offering("basic_monthly");
        var session = new CheckoutSession("session", "tenant-1", item.productCode(), item.productId(),
                item.offeringId(), item.offeringVersion(), item.commercialPriceReference(), item.priceSnapshot(),
                "owner", null, "PENDING");
        when(sessions.lockForSettlement("session")).thenReturn(Optional.of(session));
        TenantContext.set("tenant-2");
        assertThrows(PlatformException.class, () -> service.cancelCheckout("session", "owner"));
        verifyNoInteractions(orders);
        TenantContext.set("tenant-1");
        assertThrows(PlatformException.class, () -> service.cancelCheckout("session", null));
        assertThrows(PlatformException.class, () -> service.cancelCheckout("session", "  "));
        assertThrows(PlatformException.class, () -> service.cancelCheckout("session", "other"));
        verifyNoInteractions(orders, fulfillment);
        verify(sessions, never()).closePending(anyString(), anyString());
        var event = service.cancelCheckout("session", "owner");
        assertNotNull(event.orderId());
        assertEquals("CANCELLED", event.orderStatus());
        assertEquals(0, event.orderValueMinor());
        assertEquals(0, event.amountMinorSnapshot());
        verify(sessions).closePending("session", "CANCELLED");
        verifyNoInteractions(fulfillment);
    }

    @Test void tenantIsolationAlsoAppliesWithoutTheController() {
        TenantContext.set("tenant-1");
        assertThrows(PlatformException.class, () -> service.getTotalRevenueForTenant("tenant-2"));
        assertThrows(PlatformException.class, () -> service.getRecentEvents("tenant-2", 10));
        assertThrows(PlatformException.class, () -> service.getActiveSessionsCount("tenant-2"));
        verifyNoInteractions(orders, sessions);
    }
}
