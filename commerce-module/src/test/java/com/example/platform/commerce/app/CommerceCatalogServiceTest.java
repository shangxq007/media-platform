package com.example.platform.commerce.app;

import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;
import com.example.platform.commerce.domain.ProductLineType;
import com.example.platform.commerce.domain.PurchaseMode;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CommerceCatalogServiceTest {

    private final ProductCatalogJdbcRepository catalog = CatalogTestFixtures.catalog();

    @Test
    void springWiresTheHistoricalReader() {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(org.springframework.jdbc.core.JdbcTemplate.class, () -> jdbc);
            context.register(ProductCatalogJdbcRepository.class);
            context.refresh();
            var reader = context.getBean(ProductCatalogJdbcRepository.class);
            assertNotNull(reader);
            org.mockito.Mockito.verify(jdbc).afterPropertiesSet();
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.example.platform.commerce.app.CommerceCatalogService"));
            var scope = com.example.platform.commerce.domain.CatalogReadScope.tenant("tenant-1");
            try {
                com.example.platform.shared.web.TenantContext.set("other");
                assertThrows(com.example.platform.shared.web.PlatformException.class,
                        () -> reader.requireHistorical(scope, "offer", 1));
                org.mockito.Mockito.verifyNoMoreInteractions(jdbc);
            } finally {
                com.example.platform.shared.web.TenantContext.clear();
            }
        }
    }

    @Test
    void historicalProductsKeepTheirOwnContract() {
        var scope = com.example.platform.commerce.domain.CatalogReadScope.tenant("tenant-1");
        assertThrows(IllegalArgumentException.class, () -> catalog.requireHistorical(scope, "offer-pro_monthly", 2));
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
