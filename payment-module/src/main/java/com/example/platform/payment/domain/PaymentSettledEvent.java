package com.example.platform.payment.domain;

import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;

/** Local handoff of a locked settlement. The historical order reference was the cart ID. */
public record PaymentSettledEvent(
        String eventId, String transactionId, PrincipalRef payer, String providerCode,
        String providerReference, String checkoutSessionId, String traceId,
        String cartId, Money captured) {}
