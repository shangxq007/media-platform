package com.example.platform.commerce.app;

import com.example.platform.commerce.domain.*;
import com.example.platform.commerce.infrastructure.CommerceCartRepository;
import com.example.platform.shared.web.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CommerceCartServiceTest {
    private final CommerceCartRepository carts = mock(CommerceCartRepository.class);
    private final CommerceCartService service = new CommerceCartService(CatalogTestFixtures.catalog(), carts);
    @AfterEach void clear() { TenantContext.clear(); }

    private CartLineItem line(String code, int count) {
        var item = CatalogTestFixtures.offering(code);
        return new CartLineItem(code, count, item.productId(), item.offeringId(), item.offeringVersion(),
                item.commercialPriceReference(), item.priceSnapshot().amountMinor(), item.priceSnapshot().currency());
    }

    @Test void historicalCartPreservesQuantityAmountAndRecipient() {
        TenantContext.set("tenant-1");
        var cart = new CommerceCart("cart", "tenant-1", "user-1",
                List.of(line("basic_monthly", 2), line("credit_pack_50", 1)), Instant.EPOCH, Instant.EPOCH);
        when(carts.findById("cart")).thenReturn(Optional.of(cart));
        var products = service.resolveLines("cart", "user-1");
        assertEquals(2, products.size());
        assertEquals(3, products.stream().mapToInt(CanonicalProduct::quantity).sum());
        assertEquals(10998, products.stream().mapToLong(p -> p.total().amountMinor()).sum());
        assertThrows(IllegalArgumentException.class, () -> line("basic_monthly", 0));
        assertThrows(IllegalStateException.class, () -> service.resolveLines("cart", "other"));
        TenantContext.set("foreign");
        assertThrows(com.example.platform.shared.web.PlatformException.class, () -> service.resolveLines("cart", "user-1"));
    }
}
