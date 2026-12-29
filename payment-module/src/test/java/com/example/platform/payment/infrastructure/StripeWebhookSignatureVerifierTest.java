package com.example.platform.payment.infrastructure;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StripeWebhookSignatureVerifierTest {

    @Test
    void verifiesValidV1Signature() throws Exception {
        String secret = "whsec_test";
        String body = "{\"id\":\"evt_1\"}";
        long ts = System.currentTimeMillis() / 1000L;
        String payload = ts + "." + body;
        String sig = PaymentWebhookAdapterTest.hmac(secret, payload);
        Map<String, String> headers = Map.of("Stripe-Signature", "t=" + ts + ",v1=" + sig);
        assertTrue(PaymentWebhookSignatures.stripe(headers, body, secret));
    }

    @Test
    void acceptsTheOriginalBodyOnlyWithinTheRetainedWindow() throws Exception {
        String body = "{}";
        String secret = "test";
        long now = java.time.Instant.now().getEpochSecond();
        for (long timestamp : new long[]{now - 900, now + 900, Long.MIN_VALUE, Long.MAX_VALUE}) {
            String signature = PaymentWebhookAdapterTest.hmac(secret, timestamp + "." + body);
            assertFalse(PaymentWebhookSignatures.stripe(
                    Map.of("stripe-signature", "t=" + timestamp + ",v1=" + signature), body, secret));
        }
        String signature = PaymentWebhookAdapterTest.hmac(secret, now + "." + body);
        assertFalse(PaymentWebhookSignatures.stripe(
                Map.of("Stripe-Signature", "t=" + now + ",v1=" + signature), body + " ", secret));
        assertFalse(PaymentWebhookSignatures.stripe(Map.of("Stripe-Signature", "v1=" + signature), body, secret));
    }

    @Test
    void rejectsMissingSecret() {
        assertFalse(PaymentWebhookSignatures.stripe(Map.of(), "{}", ""));
    }
}
