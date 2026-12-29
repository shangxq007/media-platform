package com.example.platform.commerce.app;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.commerce.domain.*;
import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.test.TestDatabaseSchema;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Historical access after retirement of storefront and catalog commands. No product or payment calls. */
class ProductCatalogAuthorityPostgresTest extends PostgresTestContainerSupport {
    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static CommerceCatalogService reader;
    private static final CatalogReadScope SCOPE = CatalogReadScope.tenant("tenant-a");

    @BeforeAll static void schema() {
        TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        jdbc = new JdbcTemplate(dataSource);
        reader = new CommerceCatalogService(new ProductCatalogJdbcRepository(jdbc));
        jdbc.update("""
                insert into commerce.commerce_product
                  (id,product_code,product_line_type,display_name,lifecycle_state,version,created_at,updated_at)
                  values ('prod-pro','pro','BASE_SUBSCRIPTION','Pro','RETIRED',3,now(),now())
                """);
        jdbc.update("""
                insert into commerce.commercial_offering
                  (id,product_id,offering_key,offering_version,lifecycle_state,row_version,purchase_mode,tenant_scope,
                   market_scope,valid_from,valid_to,entitlement_bundle_ref,entitlement_bundle_version,quota_profile_ref,
                   quota_profile_version,subscription_plan_ref,subscription_plan_version,commercial_price_ref,
                   commercial_price_version,amount_minor_snapshot,currency_code_snapshot,created_at,updated_at)
                  values ('offer-pro','prod-pro','pro-monthly',1,'RETIRED',3,'SUBSCRIPTION','tenant-a','US',
                          '2020-01-01','2020-12-31','bundle-pro',3,'quota-pro',4,'plan-pro',2,'price-pro',7,9999,'USD',now(),now()),
                         ('offer-pro-eu','prod-pro','pro-monthly',2,'RETIRED',2,'SUBSCRIPTION','tenant-a','EU',
                          '2021-01-01',null,'bundle-pro',4,'quota-pro',5,'plan-pro',3,'price-eu',8,4999,'EUR',now(),now())
                """);
        jdbc.update("""
                insert into commerce.provider_product_mapping
                  (id,provider_code,external_product_ref,external_price_ref,product_id,offering_id,offering_version,
                   version,created_at,updated_at)
                  values ('map-1','history','external-pro','external-price','prod-pro','offer-pro',1,1,now(),now())
                """);
        jdbc.update("""
                insert into commerce.product_catalog_command
                  (id,catalog_scope,actor_tenant_id,actor_principal_type,actor_principal_id,command_type,idempotency_key,
                   payload_fingerprint,product_id,offering_id,provider_mapping_id,result_state,result_version,
                   source,reason,trace_id,created_at)
                  values ('audit-1','tenant-a','tenant-a','USER','history','MAP_PROVIDER','history-1',
                          repeat('a',64),'prod-pro','offer-pro','map-1','RETIRED',3,'test','history','trace',now())
                """);
    }

    @BeforeEach void bind() { TenantContext.set(SCOPE.tenantId()); }
    @AfterEach void clear() { TenantContext.clear(); }
    @AfterAll static void close() { closeDataSource(dataSource); }

    @Test void referencesAndMoneySnapshotAreExactAndNotExecutionCost() {
        CommercialOffering offering = reader.requireHistorical(SCOPE, "offer-pro", 1);
        assertEquals(new AuthorityReference("price-pro", 7), offering.commercialPriceReference());
        assertEquals(new Money(9999, "USD"), offering.priceSnapshot());
        assertEquals(new AuthorityReference("bundle-pro", 3), offering.entitlementBundleReference());
        assertEquals(new AuthorityReference("quota-pro", 4), offering.quotaProfileReference());
        assertEquals(new AuthorityReference("plan-pro", 2), offering.subscriptionPlanReference());
        assertFalse(CommercialOffering.class.getRecordComponents()[0].getType().getName().contains("ExecutionCost"));
    }

    @Test void stableProductOwnsMultipleOfferingVersionsAndMarkets() {
        var original = reader.requireHistorical(SCOPE, "offer-pro", 1);
        var second = reader.requireHistorical(SCOPE, "offer-pro-eu", 2);
        assertEquals("prod-pro", original.productId());
        assertEquals(original.productId(), second.productId());
        assertEquals("US", original.marketScope());
        assertEquals("EU", second.marketScope());
        assertEquals(OfferingLifecycleState.RETIRED, original.lifecycleState());
        assertEquals(new Money(4999, "EUR"), second.priceSnapshot());
        assertEquals(new AuthorityReference("price-eu", 8), second.commercialPriceReference());
        assertEquals(2, jdbc.queryForObject("select count(*) from commerce.commercial_offering where product_id='prod-pro'", Integer.class));
    }

    @Test void wrongVersionOrMissingPinCannotResolveToAnotherOffering() {
        assertThrows(IllegalArgumentException.class, () -> reader.requireHistorical(SCOPE, "offer-pro", 2));
        assertThrows(IllegalArgumentException.class, () -> reader.requireHistorical(SCOPE, "offer-pro-eu", 1));
        assertThrows(IllegalArgumentException.class, () -> reader.requireHistorical(SCOPE, "unknown", 1));
        assertEquals("seed-product-pro", reader.requireHistorical(SCOPE, "seed-offer-pro", 1).productId());
    }

    @Test void tenantScopeIsNotAnAuthorityOverride() {
        TenantContext.clear();
        assertThrows(PlatformException.class, () -> reader.requireHistorical(SCOPE, "offer-pro", 1));
        TenantContext.set("tenant-b");
        assertThrows(PlatformException.class, () -> reader.requireHistorical(SCOPE, "offer-pro", 1));
        assertThrows(IllegalArgumentException.class, () -> reader.requireHistorical(CatalogReadScope.tenant("tenant-b"), "offer-pro", 1));
        assertThrows(IllegalArgumentException.class, () -> CatalogReadScope.tenant("GLOBAL"));
    }

    @Test void concurrentReadsCannotMutateMappingsOrCommandHistory() throws Exception {
        var before = snapshot();
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<CommercialOffering> read = () -> {
                try {
                    TenantContext.set(SCOPE.tenantId());
                    return reader.requireHistorical(SCOPE, "offer-pro", 1);
                } finally { TenantContext.clear(); }
            };
            var first = pool.submit(read);
            var second = pool.submit(read);
            assertEquals(first.get(), second.get());
        }
        assertEquals(before, snapshot());
        assertEquals("a".repeat(64), before.get("payload_fingerprint"));
        assertEquals("external-price", before.get("external_price_ref"));
    }

    private static java.util.Map<String,Object> snapshot() {
        return jdbc.queryForMap("""
                select c.payload_fingerprint, c.result_version, c.result_state, m.external_price_ref, m.version,
                       o.amount_minor_snapshot, o.row_version, p.lifecycle_state
                from commerce.product_catalog_command c join commerce.provider_product_mapping m on c.provider_mapping_id=m.id
                join commerce.commercial_offering o on m.offering_id=o.id and m.offering_version=o.offering_version
                join commerce.commerce_product p on p.id=m.product_id
                where c.id='audit-1' and c.idempotency_key='history-1'
                """);
    }
}
