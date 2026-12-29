package com.example.platform.commerce.app;

import com.example.platform.commerce.domain.*;
import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;
import org.springframework.stereotype.Service;

@Service
public class CommerceCatalogService {
    private final ProductCatalogJdbcRepository repository;

    public CommerceCatalogService(ProductCatalogJdbcRepository repository) {
        this.repository = repository;
    }

    public CommercialOffering requireHistorical(CatalogReadScope scope, String offeringId, long version) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(scope.tenantId());
        return repository.findHistorical(scope, offeringId, version).orElseThrow(() -> new IllegalArgumentException("historical offering not found: " + offeringId));
    }
    static CanonicalProduct project(CommercialOffering o) {
        return new CanonicalProduct(o.productCode(), o.purchaseMode(), o.productLineType(),
                o.entitlementBundleReference() == null ? null : o.entitlementBundleReference().key(),
                o.quotaProfileReference() == null ? null : o.quotaProfileReference().key(),
                o.subscriptionPlanReference() == null ? null : o.subscriptionPlanReference().key(),
                null, null, o.creditQuantityMinor(), o.seatQuantity(), o.seatFeatureKey(),
                o.priceSnapshot().amountMinor(), o.priceSnapshot().currency(), o.displayName());
    }
}
