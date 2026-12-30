package com.example.platform.payment.app;

import com.example.platform.payment.domain.PaymentSettledEvent;
/** Idempotent consumer port for durable Payment settlement outbox references. */
public interface PaymentSettlementProjectionPort {
    void onPaymentSettled(PaymentSettledEvent event);
}
