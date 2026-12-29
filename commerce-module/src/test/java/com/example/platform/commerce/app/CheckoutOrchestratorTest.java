package com.example.platform.commerce.app;

import com.example.platform.commerce.domain.*;
import com.example.platform.commerce.infrastructure.CheckoutSessionRepository;
import com.example.platform.commerce.infrastructure.PurchaseOrderRepository;
import com.example.platform.shared.web.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CheckoutOrchestratorTest {
    private final CommerceCatalogService catalog = CatalogTestFixtures.catalog();
    private final CheckoutSessionRepository sessions = mock(CheckoutSessionRepository.class);
    private final PurchaseOrderRepository orders = mock(PurchaseOrderRepository.class);
    private final PurchaseFulfillmentPort fulfillment = mock(PurchaseFulfillmentPort.class);
    private final CheckoutOrchestrator service = new CheckoutOrchestrator(catalog, mock(CommerceCartService.class),
            sessions, orders, fulfillment, new SimpleMeterRegistry());

    @AfterEach void clear() { TenantContext.clear(); }

    private void pending(String user) {
        TenantContext.set("tenant-1");
        var item = CatalogTestFixtures.offering("pro_monthly");
        var session = new CheckoutSession("session", "tenant-1", item.productCode(), item.productId(),
                item.offeringId(), item.offeringVersion(), item.commercialPriceReference(), item.priceSnapshot(),
                user, null, "PENDING");
        when(sessions.lockForSettlement("session")).thenReturn(Optional.of(session));
    }

    @Test void cannotSubstituteTheActorOrRepriceAnOutstandingObligation() {
        pending(null);
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout("session"));
        pending("owner");
        doReturn(CatalogTestFixtures.offering("basic_monthly")).when(catalog).requireHistorical(any(), anyString(), anyLong());
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout("session"));
        verifyNoInteractions(fulfillment);
        verify(sessions, never()).closePending(anyString(), anyString());
        verify(orders, never()).save(any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), anyLong(), any(), anyLong());
    }

    @Test void confirmCheckoutCreatesOrderWithCorrectValue() {
        pending("owner");
        var event = service.confirmCheckout("session");
        assertNotNull(event.orderId());
        assertEquals("CONFIRMED", event.orderStatus());
        assertEquals("tenant-1", event.tenantId());
        assertEquals("pro_monthly", event.canonicalProductCode());
        assertEquals("offer-pro_monthly", event.offeringId());
        assertEquals(1, event.offeringVersion());
        assertEquals("price-pro_monthly", event.commercialPriceReference().key());
        assertEquals(9999, event.amountMinorSnapshot());
        assertEquals("USD", event.currencyCodeSnapshot());
        verify(fulfillment).fulfill(argThat(c -> c.userId().equals("owner") && c.tenantId().equals("tenant-1")));
    }
}
