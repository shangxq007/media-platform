package com.example.platform.commerce.app;

import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;

import com.example.platform.commerce.api.checkout.CheckoutOrderPort.Settlement;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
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
    private static final PrincipalRef PAYER = PrincipalRef.tenantScoped("tenant-1", PrincipalType.USER, "owner");
    private static final Money PRICE = new Money(9999, "USD");
    private final CommerceCartService carts = mock(CommerceCartService.class);
    private final ProductCatalogJdbcRepository catalog = CatalogTestFixtures.catalog();
    private final CheckoutSessionRepository sessions = mock(CheckoutSessionRepository.class);
    private final PurchaseOrderRepository orders = mock(PurchaseOrderRepository.class);
    private final PurchaseFulfillmentPort fulfillment = mock(PurchaseFulfillmentPort.class);
    private final CheckoutOrchestrator service = new CheckoutOrchestrator(catalog, carts,
            sessions, orders, fulfillment, new SimpleMeterRegistry());

    @AfterEach void clear() { TenantContext.clear(); }

    private void pending(String user) {
        pending(user, null);
    }

    private void pending(String user, String cartId) {
        TenantContext.set("tenant-1");
        var item = CatalogTestFixtures.offering("pro_monthly");
        var session = new CheckoutSession("session", "tenant-1", item.productCode(), item.productId(),
                item.offeringId(), item.offeringVersion(), item.commercialPriceReference(), item.priceSnapshot(),
                user, cartId, "PENDING");
        when(sessions.lockForSettlement("session")).thenReturn(Optional.of(session));
    }

    @Test void cannotSubstituteTheActorOrRepriceAnOutstandingObligation() {
        pending(null);
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", PAYER, null, PRICE)));
        pending("owner");
        doReturn(CatalogTestFixtures.offering("basic_monthly")).when(catalog).requireHistorical(any(), anyString(), anyLong());
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", PAYER, null, PRICE)));
        verifyNoInteractions(fulfillment);
        verify(sessions, never()).closePending(anyString(), anyString());
        verify(orders, never()).save(any(), any());
    }

    @Test void mismatchedPayerCartOrCaptureHasNoEffect() {
        pending("owner");
        for (var wrong : java.util.List.of(
                PrincipalRef.tenantScoped("tenant-1", PrincipalType.USER, "other"),
                PrincipalRef.tenantScoped("tenant-1", PrincipalType.ORGANIZATION, "owner"),
                PrincipalRef.tenantScoped("tenant-2", PrincipalType.USER, "owner"),
                new PrincipalRef("tenant-1", PrincipalType.USER, "owner", "workspace", null))) {
            assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", wrong, null, PRICE)));
        }
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", PAYER, "other", PRICE)));
        for (var amount : java.util.List.of(new Money(9999, "EUR"), new Money(9998, "USD"), new Money(0, "USD"))) {
            assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", PAYER, null, amount)));
        }
        verifyNoInteractions(fulfillment, carts);
        verify(sessions, never()).closePending(anyString(), anyString());
        verify(orders, never()).save(any(), any());
    }

    @Test void cartUsesAllPinnedLinesAndRejectsTheSingleOfferAmount() {
        pending("owner", "cart");
        when(carts.resolveLines("cart", "owner")).thenReturn(java.util.List.of(
                new CanonicalProduct(CatalogTestFixtures.offering("pro_monthly"), 1),
                new CanonicalProduct(CatalogTestFixtures.offering("credit_pack_50"), 1)));
        assertThrows(IllegalStateException.class, () -> service.confirmCheckout(new Settlement("session", PAYER, "cart", PRICE)));
        verifyNoInteractions(fulfillment);
        verify(sessions, never()).closePending(anyString(), anyString());
        var order = service.confirmCheckout(new Settlement("session", PAYER, "cart", new Money(14999, "USD")));
        assertEquals(14999, order.amountMinorSnapshot());
        verify(orders).save(argThat(session -> "cart".equals(session.cartId())), eq(order));
        verify(fulfillment).fulfill(argThat(c -> order.orderId().equals(c.orderId())
                && c.products().size() == 2 && c.products().getLast().offering().creditQuantityMinor() == 5000));
    }

    @Test void confirmCheckoutCreatesOrderWithCorrectValue() {
        pending("owner");
        var event = service.confirmCheckout(new Settlement("session", PAYER, null, PRICE));
        assertNotNull(event.orderId());
        assertEquals("CONFIRMED", event.orderStatus());
        assertEquals("tenant-1", event.tenantId());
        assertEquals("pro_monthly", event.canonicalProductCode());
        assertEquals("offer-pro_monthly", event.offeringId());
        assertEquals(1, event.offeringVersion());
        assertEquals("price-pro_monthly", event.commercialPriceReference().key());
        assertEquals(9999, event.amountMinorSnapshot());
        assertEquals("USD", event.currencyCodeSnapshot());
        verify(fulfillment).fulfill(argThat(c -> c.userId().equals("owner") && c.tenantId().equals("tenant-1")
                && c.products().getFirst().offering().entitlementBundleReference()
                        .equals(new AuthorityReference("bundle-pro_monthly", 1))));
    }
}
