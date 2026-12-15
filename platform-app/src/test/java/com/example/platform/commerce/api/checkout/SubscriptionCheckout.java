package com.example.platform.commerce.api.checkout;

import com.example.platform.commerce.api.dto.CreateCheckoutSessionRequest;
import com.example.platform.commerce.app.CheckoutOrchestrator;

/** Initiate through Commerce. Settlement tests only need the resulting identity. */
public final class SubscriptionCheckout {
    private SubscriptionCheckout() {}

    public static String create(CheckoutOrchestrator checkout, String tenant, String owner) {
        return checkout.createSession(new CreateCheckoutSessionRequest(
                tenant, "pro_monthly", owner, "subscription", "https://test.invalid/success", null))
                .checkoutSessionId();
    }
}
