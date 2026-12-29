package com.example.platform.commerce.domain;

/**
 * Platform-owned catalog SKU. Provider product IDs map here; never the reverse.
 */
public record CanonicalProduct(
        String productCode,
        PurchaseMode purchaseMode,
        ProductLineType lineType,
        String featureBundleCode,
        String quotaProfileCode,
        /** Billing {@code SubscriptionPlan.planKey}; required for subscription line types. */
        String planKey,
        /** Entitlement tier (FREE/PRO/TEAM/ENTERPRISE) for {@link ProductLineType#BASE_SUBSCRIPTION}. */
        String tierKey,
        /** Entitlement bundle grant key for {@link ProductLineType#ADD_ON_SUBSCRIPTION}. */
        String bundleKey,
        /** Credits to add for {@link ProductLineType#CREDIT_PACK} (minor units). */
        Long creditAmountMinor,
        /** Seats to add for {@link ProductLineType#SEAT_PACK}. */
        Integer includedSeats,
        /** Workspace pool feature key for seat packs (e.g. {@code render.minutes}). */
        String seatFeatureKey,
        long priceMinor,
        String currencyCode,
        String displayName) {

    /** Backward-compatible view for APIs that still expose purchase mode as a string. */
    public String purchaseModeName() {
        return purchaseMode.name().toLowerCase();
    }
}
