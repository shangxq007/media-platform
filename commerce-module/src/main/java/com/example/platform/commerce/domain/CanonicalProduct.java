package com.example.platform.commerce.domain;

import com.example.platform.shared.commercial.Money;
import java.util.Objects;

/** A historical line retains the pinned offering, including every authority reference. */
public record CanonicalProduct(CommercialOffering offering, int quantity) {
    public CanonicalProduct {
        Objects.requireNonNull(offering, "offering");
        if (quantity < 1) throw new IllegalArgumentException("Positive quantity required");
    }

    public Money total() {
        return offering.priceSnapshot().multiply(quantity);
    }
}
