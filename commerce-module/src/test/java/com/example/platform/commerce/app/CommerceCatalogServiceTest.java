package com.example.platform.commerce.app;

import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;
import com.example.platform.commerce.domain.ProductLineType;
import com.example.platform.commerce.domain.PurchaseMode;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CommerceCatalogServiceTest {

    private final CommerceCatalogService catalog = CatalogTestFixtures.catalog();

    @Test
    void springWiresTheHistoricalReader() {
        var repository = mock(ProductCatalogJdbcRepository.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ProductCatalogJdbcRepository.class, () -> repository);
            context.register(CommerceCatalogService.class);
            context.refresh();

            assertNotNull(context.getBean(CommerceCatalogService.class));
        }
    }

    @Test
    void historicalProductsKeepTheirOwnContract() {
        var scope = com.example.platform.commerce.domain.CatalogReadScope.tenant("tenant-1");
        var pro = catalog.requireHistorical(scope, "offer-pro_monthly", 1);
        assertEquals(ProductLineType.BASE_SUBSCRIPTION, pro.productLineType());
        assertEquals(PurchaseMode.SUBSCRIPTION, pro.purchaseMode());
        assertEquals("pro_monthly", pro.subscriptionPlanReference().key());
        assertEquals("bundle-pro_monthly", pro.entitlementBundleReference().key());
        assertEquals(ProductLineType.ADD_ON_SUBSCRIPTION,
                catalog.requireHistorical(scope, "offer-addon_gpu_monthly", 1).productLineType());
        assertEquals(5000L, catalog.requireHistorical(scope, "offer-credit_pack_50", 1).creditQuantityMinor());
    }
}
