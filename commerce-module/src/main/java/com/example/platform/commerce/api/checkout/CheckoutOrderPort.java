package com.example.platform.commerce.api.checkout;

import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.commerce.domain.PurchaseOrderCreatedEvent;

/** Commerce's existing order confirmation boundary for a durable payment handoff.
 * The owner resolves the persisted checkout principal; a consumer cannot override it.
 */
public interface CheckoutOrderPort {
    /** Evidence to match against the locked checkout. Only the persisted session determines the owner. */
    record Settlement(String sessionId, PrincipalRef payer, String cartId, Money captured) {}

    PurchaseOrderCreatedEvent confirmCheckout(Settlement payment);
}
