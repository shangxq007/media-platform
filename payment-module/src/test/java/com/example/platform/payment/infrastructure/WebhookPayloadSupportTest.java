package com.example.platform.payment.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.payment.domain.PaymentState;
import org.junit.jupiter.api.Test;

class WebhookPayloadSupportTest {
    @Test
    void usesProviderEventIdentityAndNestedTransactionReference() {
        var parsed = WebhookPayloadSupport.parseCommerceWebhook("""
                {"id":"evt_1","type":"checkout.session.completed","created":1700000000,
                 "data":{"object":{"id":"cs_1","payment_status":"paid",
                 "metadata":{"checkout_session_id":"checkout-1"}}}}
                """);
        assertEquals("evt_1", parsed.eventId());
        assertEquals("cs_1", parsed.providerReference());
        assertEquals(PaymentState.SETTLED, parsed.canonicalState());
        assertEquals("checkout-1", parsed.checkoutSessionId());
    }

    @Test
    void unpaidStatusNeverMatchesPaidSubstring() {
        var parsed = WebhookPayloadSupport.parseCommerceWebhook("""
                {"id":"evt_unpaid","type":"checkout.session.updated","created":1700000001,
                 "data":{"object":{"id":"cs_unpaid","payment_status":"unpaid"}}}
                """);
        assertEquals(PaymentState.PENDING, parsed.canonicalState());
    }

    @Test
    void completionAndSubstringsAreInsufficientToConfirmPayment() {
        for (String type : java.util.List.of("payment.unpaid", "checkout.session.completed",
                "payment.incomplete", "unrelated.paid", "payment.unsuccessful")) {
            assertEquals(PaymentState.PENDING, parse(type, "").canonicalState(), type);
        }
        assertEquals(PaymentState.PENDING, parse("checkout.session.completed", ",\"status\":\"complete\"").canonicalState());
        assertEquals(PaymentState.REFUNDED, parse("refund.succeeded", ",\"status\":\"succeeded\"").canonicalState());
        assertEquals(PaymentState.SETTLED, parse("payment.succeeded", "").canonicalState());
        assertEquals(PaymentState.CANCELLED, parse("checkout.session.expired", "").canonicalState());
        assertEquals(PaymentState.FAILED, parse("payment_failed", "").canonicalState());
        assertEquals(PaymentState.AUTHORIZED, parse("payment.authorized", "").canonicalState());
    }

    @Test
    void rejectsAmbiguousPayloadsWithoutGuessingPaymentOrOrdering() {
        for (String fields : java.util.List.of(
                ",\"status\":\"unpaid\",\"status\":\"paid\"",
                ",\"status\":\"paid\",\"data\":{\"object\":{\"payment_status\":\"unpaid\"}}",
                ",\"status\":\"paid\",\"data\":{\"object\":{\"status\":\"failed\"}}",
                ",\"externalReference\":\"other\"", ",\"version\":1.2", ",\"version\":-1",
                ",\"created\":12,\"version\":\"bad\"", ",\"status\":{}", ",\"status\":\"unknown\"")) {
            assertThrows(IllegalArgumentException.class, () -> parse("payment.succeeded", fields), fields);
        }
        assertThrows(IllegalArgumentException.class, () -> parse("payment.failed", ",\"status\":\"paid\""));
        assertThrows(IllegalArgumentException.class, () -> WebhookPayloadSupport.parseCommerceWebhook(
                "{\"id\":\"evt\",\"type\":\"payment.succeeded\"}"));
        assertThrows(IllegalArgumentException.class, () -> WebhookPayloadSupport.parseCommerceWebhook(
                "{\"id\":\"evt\",\"type\":\"payment.succeeded\",\"payment_id\":\"p\"} {}"));
    }

    private static com.example.platform.payment.domain.WebhookParseResult parse(String event, String fields) {
        return WebhookPayloadSupport.parseCommerceWebhook(
                "{\"id\":\"evt\",\"type\":\"" + event + "\",\"payment_id\":\"p\"" + fields + "}");
    }

    @Test
    void missingProviderEventIdentityFailsClosed() {
        assertThrows(IllegalArgumentException.class, () ->
                WebhookPayloadSupport.parseCommerceWebhook(
                        "{\"type\":\"payment.succeeded\",\"providerReference\":\"pi_1\"}"));
    }
}
