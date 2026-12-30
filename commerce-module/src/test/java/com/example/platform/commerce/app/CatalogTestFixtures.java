package com.example.platform.commerce.app;

import com.example.platform.commerce.infrastructure.ProductCatalogJdbcRepository;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.platform.commerce.domain.*;
import com.example.platform.shared.commercial.Money;
import java.time.Instant;

final class CatalogTestFixtures {
    static ProductCatalogJdbcRepository catalog() {
        ProductCatalogJdbcRepository service = mock(ProductCatalogJdbcRepository.class);
        when(service.requireHistorical(any(), anyString(), anyLong())).thenAnswer(i -> {
            CatalogReadScope scope = i.getArgument(0);
            var result = offeringById(i.getArgument(1));
            if (!scope.tenantId().equals("tenant-1") || !result.offeringId().equals(i.getArgument(1))
                    || result.offeringVersion() != i.<Long>getArgument(2)) {
                throw new IllegalArgumentException("Unknown historical test offering");
            }
            return result;
        });
        return service;
    }
    static CommercialOffering offeringById(String id) { return offering(id.replace("offer-", "")); }
    static CommercialOffering offering(String code) {
        PurchaseMode mode = code.startsWith("credit") ? PurchaseMode.CREDIT_PACK : code.startsWith("seat") ? PurchaseMode.SEAT_PACK : PurchaseMode.SUBSCRIPTION;
        long amount = code.equals("pro_monthly") ? 9999 : code.equals("basic_monthly") ? 2999 : code.equals("credit_pack_50") ? 5000 : 1999;
        ProductLineType line = mode == PurchaseMode.CREDIT_PACK ? ProductLineType.CREDIT_PACK
                : mode == PurchaseMode.SEAT_PACK ? ProductLineType.SEAT_PACK
                : code.startsWith("addon_") ? ProductLineType.ADD_ON_SUBSCRIPTION : ProductLineType.BASE_SUBSCRIPTION;
        return new CommercialOffering("offer-"+code,"product-"+code,code,line,code,code,1,OfferingLifecycleState.ACTIVE,2,mode,
                "GLOBAL","GLOBAL",Instant.EPOCH,null, mode==PurchaseMode.SUBSCRIPTION?new AuthorityReference("bundle-"+code,1):null,
                null,mode==PurchaseMode.SUBSCRIPTION?new AuthorityReference(code,1):null,new AuthorityReference("price-"+code,1),
                new Money(amount,"USD"),mode==PurchaseMode.CREDIT_PACK?amount:null,mode==PurchaseMode.SEAT_PACK?5:null,
                mode==PurchaseMode.SEAT_PACK?"render.minutes":null,Instant.EPOCH,Instant.EPOCH);
    }
    private CatalogTestFixtures() {}
}
