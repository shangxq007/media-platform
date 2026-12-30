package com.example.platform.commerce.app;

import com.example.platform.commerce.domain.CanonicalProduct;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** One locked, confirmed order. The wallet and ledger both deduplicate by order. */
public record PurchaseFulfillmentCommand(
        String orderId, String tenantId, String userId, List<CanonicalProduct> products,
        int periodDays, Instant occurredAt) {

    public PurchaseFulfillmentCommand {
        products = List.copyOf(products);
        if (products.isEmpty() || periodDays <= 0) throw new IllegalArgumentException("Invalid purchase terms");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
