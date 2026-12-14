package com.example.platform.commerce.api;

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
                assertThrows(PlatformException.class, () -> api.listProducts(tenant, "GLOBAL"));
            }
            verifyNoInteractions(orders);
            assertEquals(List.of(), api.listProducts("t", "US"));
            verify(orders).listCatalogProducts("t", "US");
        } finally {
            TenantContext.clear();
        }
    }
}
