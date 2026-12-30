package com.example.platform.commerce.api.checkout;

import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.commerce.domain.PurchaseOrderCreatedEvent;

/** Commerce's existing order confirmation boundary for a durable payment handoff.
 * The owner resolves the persisted checkout principal; a consumer cannot override it.
 */
public interface CheckoutOrderPort {
    PurchaseOrderCreatedEvent confirmCheckout(String checkoutSessionId, PrincipalRef payer,
                                               String cartId, Money captured);
}
