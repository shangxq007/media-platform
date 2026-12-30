package com.example.platform.commerce.api;

import com.example.platform.commerce.api.checkout.CheckoutOrderPort.Settlement;
import com.example.platform.commerce.app.CheckoutOrchestrator;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogReadScopeTest {
    @Test void filterIsBoundToTheAuthenticatedTenant() {
        var orders = mock(CheckoutOrchestrator.class);
        var api = new CommerceController(orders);
        try {
            TenantContext.set("t");
            for (var tenant : List.of("other", " ", "GLOBAL")) {
                assertThrows(PlatformException.class, () -> api.getRecentEvents(tenant, 10));
            }
            verifyNoInteractions(orders);
            assertEquals(List.of(), api.getRecentEvents("t", 10));
            verify(orders).getRecentEvents("t", 10);
            assertThrows(PlatformException.class, () -> api.getTotalRevenueForTenant("foreign"));
            assertThrows(PlatformException.class, () -> api.getActiveSessionsCount("foreign"));
            TenantContext.clear();
            assertThrows(PlatformException.class, () -> api.getRecentEvents("t", 10));
            assertThrows(PlatformException.class, () -> api.cancelCheckout("x", "owner"));
            verifyNoMoreInteractions(orders);
        } finally {
            TenantContext.clear();
        }
    }

    @Test void salesEntrypointsAreAbsent() {
        for (var type : List.of(CommerceController.class, CheckoutOrchestrator.class,
                com.example.platform.commerce.app.CommerceCartService.class)) {
            for (var method : type.getDeclaredMethods()) {
                assertFalse(List.of("listProducts", "listCatalogProducts", "createSession", "createCheckoutSession",
                        "createCart", "addLine", "removeLine").contains(method.getName()));
                if (method.getName().equals("confirmCheckout")) {
                    assertSame(CheckoutOrchestrator.class, type);
                    assertArrayEquals(new Class<?>[]{Settlement.class}, method.getParameterTypes());
                }
            }
        }
    }
}
