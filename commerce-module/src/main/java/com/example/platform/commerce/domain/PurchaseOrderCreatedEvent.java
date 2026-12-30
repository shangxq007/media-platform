package com.example.platform.commerce.domain;

public record PurchaseOrderCreatedEvent(String orderId, String tenantId, String canonicalProductCode, String orderStatus,
        String offeringId, long offeringVersion, AuthorityReference commercialPriceReference,
        long amountMinorSnapshot, String currencyCodeSnapshot) {

    public long orderValueMinor() {
        if ("CANCELLED".equals(orderStatus)) {
            return 0;
        }
        return amountMinorSnapshot;
    }
}
