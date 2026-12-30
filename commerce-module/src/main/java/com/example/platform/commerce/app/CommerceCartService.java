package com.example.platform.commerce.app;

import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;

import com.example.platform.commerce.domain.CanonicalProduct;
import com.example.platform.commerce.domain.CatalogReadScope;
import com.example.platform.commerce.infrastructure.CommerceCartRepository;
import com.example.platform.shared.web.TenantGuard;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Resolve a persisted cart for an outstanding settlement. There are no cart mutations. */
@Service
public class CommerceCartService {
    private final ProductCatalogJdbcRepository catalog;
    private final CommerceCartRepository carts;

    public CommerceCartService(ProductCatalogJdbcRepository catalog, CommerceCartRepository carts) {
        this.catalog = catalog;
        this.carts = carts;
    }

    List<CanonicalProduct> resolveLines(String cartId, String recipient) {
        var cart = carts.findById(cartId).orElseThrow(() -> new IllegalArgumentException("Cart unavailable"));
        TenantGuard.assertSameTenant(cart.tenantId());
        if (!recipient.equals(cart.userId()) || cart.lines().isEmpty()) {
            throw new IllegalStateException("Cart ownership or contents unresolved");
        }
        var scope = CatalogReadScope.tenant(cart.tenantId());
        List<CanonicalProduct> products = new ArrayList<>();
        for (var line : cart.lines()) {
            var offering = catalog.requireHistorical(scope, line.offeringId(), line.offeringVersion());
            if (!line.productId().equals(offering.productId()) || !line.productCode().equals(offering.productCode())
                    || !line.commercialPriceReference().equals(offering.commercialPriceReference())
                    || line.amountMinorSnapshot() != offering.priceSnapshot().amountMinor()
                    || !line.currencyCodeSnapshot().equals(offering.priceSnapshot().currency())) {
                throw new IllegalStateException("Cart snapshot differs from pinned offering");
            }
            products.add(new CanonicalProduct(offering, line.quantity()));
        }
        return List.copyOf(products);
    }
}
