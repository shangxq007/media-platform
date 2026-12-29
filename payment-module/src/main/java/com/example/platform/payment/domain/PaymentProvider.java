package com.example.platform.payment.domain;

public interface PaymentProvider {
    ProviderCode code();
    PaymentVerificationResult verifyPayment(ProviderVerificationRequest command);
    ProviderRefundResult refund(ProviderRefundRequest command);
}
